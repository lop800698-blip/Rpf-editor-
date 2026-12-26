package com.example.rpf.editor

import com.example.rpf.model.RpfArchive
import com.example.rpf.model.RpfEntry
import com.example.rpf.model.RpfException
import java.io.File
import java.io.InputStream

/**
 * Staged edit operations applied non-destructively during archive rebuild.
 * Original source archive files are never mutated in place.
 */
sealed class StagedPayload {
    data class FromFile(val file: File, val compress: Boolean) : StagedPayload()
    data class FromBytes(val bytes: ByteArray, val compress: Boolean) : StagedPayload()

    fun sizeBytes(): Long = when (this) {
        is FromFile -> file.length()
        is FromBytes -> bytes.size.toLong()
    }

    fun openStream(): InputStream = when (this) {
        is FromFile -> file.inputStream()
        is FromBytes -> bytes.inputStream()
    }

    val shouldCompress: Boolean
        get() = when (this) {
            is FromFile -> compress
            is FromBytes -> compress
        }
}

sealed class RpfEditAction {
    abstract val targetPath: String

    data class ReplaceFile(
        override val targetPath: String,
        val payload: StagedPayload
    ) : RpfEditAction()

    data class AddFile(
        val parentPath: String,
        val fileName: String,
        val payload: StagedPayload
    ) : RpfEditAction() {
        override val targetPath: String
            get() = if (parentPath.isEmpty()) fileName else "$parentPath/$fileName"
    }

    data class CreateFolder(
        val parentPath: String,
        val folderName: String
    ) : RpfEditAction() {
        override val targetPath: String
            get() = if (parentPath.isEmpty()) folderName else "$parentPath/$folderName"
    }

    data class RenameEntry(
        override val targetPath: String,
        val newName: String
    ) : RpfEditAction()

    data class DeleteEntry(
        override val targetPath: String
    ) : RpfEditAction()
}

/**
 * Represents a virtual entry node inside the staged editor tree (combining original + pending edits).
 */
sealed class VirtualNode {
    abstract val name: String
    abstract val parentPath: String
    abstract val fullPath: String
    abstract val isModified: Boolean
    abstract val isNew: Boolean

    data class Folder(
        override val name: String,
        override val parentPath: String,
        override val fullPath: String,
        override val isModified: Boolean = false,
        override val isNew: Boolean = false,
        val originalEntry: RpfEntry.DirectoryEntry? = null,
        val children: MutableList<VirtualNode> = mutableListOf()
    ) : VirtualNode()

    data class ExistingBinary(
        override val name: String,
        override val parentPath: String,
        override val fullPath: String,
        val originalEntry: RpfEntry.BinaryFileEntry,
        override val isModified: Boolean = false,
        val replacement: StagedPayload? = null
    ) : VirtualNode() {
        override val isNew: Boolean = false
    }

    data class ExistingResource(
        override val name: String,
        override val parentPath: String,
        override val fullPath: String,
        val originalEntry: RpfEntry.ResourceFileEntry,
        override val isModified: Boolean = false,
        val replacement: StagedPayload? = null
    ) : VirtualNode() {
        override val isNew: Boolean = false
    }

    data class NewFile(
        override val name: String,
        override val parentPath: String,
        override val fullPath: String,
        val payload: StagedPayload
    ) : VirtualNode() {
        override val isModified: Boolean = true
        override val isNew: Boolean = true
    }
}

/**
 * Maintains staged non-destructive edits against a base [RpfArchive] and constructs
 * the validated virtual tree used by both the UI Browser and [com.example.rpf.rebuilder.Rpf7Rebuilder].
 */
class RpfEditorSession(
    val baseArchive: RpfArchive
) {
    private val _actions = mutableListOf<RpfEditAction>()
    val actions: List<RpfEditAction> get() = _actions.toList()
    val pendingCount: Int get() = _actions.size
    val hasChanges: Boolean get() = _actions.isNotEmpty()

    fun addAction(action: RpfEditAction) {
        if (!baseArchive.header.encryptionType.isEditable) {
            throw RpfException.UnsupportedEncryption(
                baseArchive.header.encryptionType,
                baseArchive.header.rawEncryption
            )
        }
        // Validate action cleanly against current virtual state
        val root = buildVirtualTree()
        when (action) {
            is RpfEditAction.CreateFolder -> {
                val cleanName = validateEntryName(action.folderName)
                val parent = findFolder(root, action.parentPath)
                    ?: throw RpfException.EditConflict("Parent folder '${action.parentPath}' does not exist.")
                ensureNoDuplicate(parent, cleanName)
                _actions.add(action.copy(folderName = cleanName))
            }
            is RpfEditAction.AddFile -> {
                val cleanName = validateEntryName(action.fileName)
                val parent = findFolder(root, action.parentPath)
                    ?: throw RpfException.EditConflict("Parent folder '${action.parentPath}' does not exist.")
                ensureNoDuplicate(parent, cleanName)
                _actions.add(action.copy(fileName = cleanName))
            }
            is RpfEditAction.ReplaceFile -> {
                val existing = findNode(root, action.targetPath)
                    ?: throw RpfException.EditConflict("Target file '${action.targetPath}' was not found.")
                if (existing is VirtualNode.Folder) {
                    throw RpfException.EditConflict("Cannot replace a folder with file bytes.")
                }
                _actions.add(action)
            }
            is RpfEditAction.RenameEntry -> {
                if (action.targetPath.isEmpty()) {
                    throw RpfException.EditConflict("Cannot rename the root directory.")
                }
                val cleanName = validateEntryName(action.newName)
                val existing = findNode(root, action.targetPath)
                    ?: throw RpfException.EditConflict("Target entry '${action.targetPath}' was not found.")
                val parent = findFolder(root, existing.parentPath)
                    ?: throw RpfException.EditConflict("Parent directory missing for '${action.targetPath}'.")
                if (parent.children.any { it.name.equals(cleanName, ignoreCase = true) && it !== existing }) {
                    throw RpfException.EditConflict("An entry named '$cleanName' already exists in this folder.")
                }
                _actions.add(action.copy(newName = cleanName))
            }
            is RpfEditAction.DeleteEntry -> {
                if (action.targetPath.isEmpty()) {
                    throw RpfException.EditConflict("Cannot delete the root directory.")
                }
                findNode(root, action.targetPath)
                    ?: throw RpfException.EditConflict("Target entry '${action.targetPath}' was not found.")
                _actions.add(action)
            }
        }
    }

    fun clear() {
        _actions.clear()
    }

    /**
     * Builds the effective directory tree after applying all staged edits in order.
     */
    fun buildVirtualTree(): VirtualNode.Folder {
        val root = VirtualNode.Folder(
            name = "",
            parentPath = "",
            fullPath = "",
            originalEntry = baseArchive.rootDirectory
        )

        fun populate(folder: VirtualNode.Folder, path: String) {
            val children = baseArchive.childrenByPath[path].orEmpty()
            for (child in children) {
                when (child) {
                    is RpfEntry.DirectoryEntry -> {
                        val sub = VirtualNode.Folder(
                            name = child.name,
                            parentPath = path,
                            fullPath = child.fullPath,
                            originalEntry = child
                        )
                        populate(sub, child.fullPath)
                        folder.children.add(sub)
                    }
                    is RpfEntry.BinaryFileEntry -> {
                        folder.children.add(
                            VirtualNode.ExistingBinary(
                                name = child.name,
                                parentPath = path,
                                fullPath = child.fullPath,
                                originalEntry = child
                            )
                        )
                    }
                    is RpfEntry.ResourceFileEntry -> {
                        folder.children.add(
                            VirtualNode.ExistingResource(
                                name = child.name,
                                parentPath = path,
                                fullPath = child.fullPath,
                                originalEntry = child
                            )
                        )
                    }
                }
            }
        }

        populate(root, "")

        for (action in _actions) {
            when (action) {
                is RpfEditAction.CreateFolder -> {
                    val parent = findFolder(root, action.parentPath) ?: continue
                    val full = if (action.parentPath.isEmpty()) action.folderName else "${action.parentPath}/${action.folderName}"
                    parent.children.add(
                        VirtualNode.Folder(
                            name = action.folderName,
                            parentPath = action.parentPath,
                            fullPath = full,
                            isModified = true,
                            isNew = true
                        )
                    )
                }
                is RpfEditAction.AddFile -> {
                    val parent = findFolder(root, action.parentPath) ?: continue
                    val full = if (action.parentPath.isEmpty()) action.fileName else "${action.parentPath}/${action.fileName}"
                    parent.children.add(
                        VirtualNode.NewFile(
                            name = action.fileName,
                            parentPath = action.parentPath,
                            fullPath = full,
                            payload = action.payload
                        )
                    )
                }
                is RpfEditAction.ReplaceFile -> {
                    val node = findNode(root, action.targetPath) ?: continue
                    val parent = findFolder(root, node.parentPath) ?: continue
                    val idx = parent.children.indexOf(node)
                    if (idx >= 0) {
                        parent.children[idx] = when (node) {
                            is VirtualNode.ExistingBinary -> node.copy(isModified = true, replacement = action.payload)
                            is VirtualNode.ExistingResource -> node.copy(isModified = true, replacement = action.payload)
                            is VirtualNode.NewFile -> node.copy(payload = action.payload)
                            is VirtualNode.Folder -> node
                        }
                    }
                }
                is RpfEditAction.RenameEntry -> {
                    val node = findNode(root, action.targetPath) ?: continue
                    val parent = findFolder(root, node.parentPath) ?: continue
                    val idx = parent.children.indexOf(node)
                    if (idx >= 0) {
                        val newFull = if (node.parentPath.isEmpty()) action.newName else "${node.parentPath}/${action.newName}"
                        parent.children[idx] = when (node) {
                            is VirtualNode.Folder -> {
                                val updated = node.copy(name = action.newName, fullPath = newFull, isModified = true, children = node.children)
                                rewriteDescendantPaths(updated)
                                updated
                            }
                            is VirtualNode.ExistingBinary -> node.copy(name = action.newName, fullPath = newFull, isModified = true)
                            is VirtualNode.ExistingResource -> node.copy(name = action.newName, fullPath = newFull, isModified = true)
                            is VirtualNode.NewFile -> node.copy(name = action.newName, fullPath = newFull)
                        }
                    }
                }
                is RpfEditAction.DeleteEntry -> {
                    val node = findNode(root, action.targetPath) ?: continue
                    val parent = findFolder(root, node.parentPath) ?: continue
                    parent.children.remove(node)
                }
            }
        }
        return root
    }

    fun listEffectiveChildren(folderPath: String): List<VirtualNode> {
        val root = buildVirtualTree()
        return findFolder(root, folderPath)?.children.orEmpty()
    }

    fun isPathModified(fullPath: String): Boolean {
        val node = findNode(buildVirtualTree(), fullPath) ?: return false
        return node.isModified
    }

    private fun rewriteDescendantPaths(folder: VirtualNode.Folder) {
        val updatedChildren = folder.children.map { child ->
            val newFull = if (folder.fullPath.isEmpty()) child.name else "${folder.fullPath}/${child.name}"
            when (child) {
                is VirtualNode.Folder -> {
                    val f = child.copy(parentPath = folder.fullPath, fullPath = newFull, children = child.children)
                    rewriteDescendantPaths(f)
                    f
                }
                is VirtualNode.ExistingBinary -> child.copy(parentPath = folder.fullPath, fullPath = newFull)
                is VirtualNode.ExistingResource -> child.copy(parentPath = folder.fullPath, fullPath = newFull)
                is VirtualNode.NewFile -> child.copy(parentPath = folder.fullPath, fullPath = newFull)
            }
        }
        folder.children.clear()
        folder.children.addAll(updatedChildren)
    }

    private fun findFolder(root: VirtualNode.Folder, path: String): VirtualNode.Folder? {
        if (path.isEmpty()) return root
        return findNode(root, path) as? VirtualNode.Folder
    }

    private fun findNode(root: VirtualNode.Folder, path: String): VirtualNode? {
        if (path.isEmpty()) return root
        val parts = path.split('/').filter { it.isNotEmpty() }
        var current: VirtualNode = root
        for (part in parts) {
            val folder = current as? VirtualNode.Folder ?: return null
            current = folder.children.firstOrNull { it.name == part } ?: return null
        }
        return current
    }

    private fun ensureNoDuplicate(parent: VirtualNode.Folder, name: String) {
        if (parent.children.any { it.name.equals(name, ignoreCase = true) }) {
            throw RpfException.EditConflict("An entry named '$name' already exists in this folder.")
        }
    }

    private fun validateEntryName(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) throw RpfException.EditConflict("Entry name cannot be empty.")
        if (trimmed == "." || trimmed == "..") throw RpfException.EditConflict("Invalid entry name '$trimmed'.")
        if (trimmed.contains('/') || trimmed.contains('\\') || trimmed.contains('\u0000')) {
            throw RpfException.EditConflict("Entry name cannot contain slashes or null characters.")
        }
        return trimmed
    }
}
