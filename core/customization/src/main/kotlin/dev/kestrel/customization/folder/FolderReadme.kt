package dev.kestrel.customization.folder

/**
 * The text of Kestrel's README at its folder's root (spec 22.4.4; plan 8D), which Kestrel creates when a writable folder
 * has none, and never changes or deletes afterwards. It names no file of the owner's.
 */
object FolderReadme {
    const val TEXT = """# Kestrel's folder

Kestrel keeps your customizations in its own encrypted store and puts plain copies of them here, so that you can read
and edit them on the phone or on a computer.

- `instructions/` holds your instructions: `kestrel-instructions.md` is always on, and `<name>.instructions.md` applies
  where its `applyTo` says.
- Any file that you add or change here waits in Kestrel's Customizations screen until you approve it there.
- Kestrel never writes over a file here and never deletes one. When it has a newer version of a file, it writes it beside
  the file as `<name>.kestrel.md`; replace the old file with it in your file manager.
- Other apps that may read your files, such as a sync app, and a computer over USB can read this folder. Kestrel never
  writes a secret here: what looks like a code, a card number or a token stays only in its encrypted store.
"""
}
