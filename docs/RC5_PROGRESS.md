# RC5 — implementation in progress

Separate development branch, not a released candidate. RC4 main stays unchanged until all agreed components pass verification.

UI stage: Android Caveat font and license copied byte-for-byte, legacy Android launcher vector rasterized to 16/24/32/48/64/128/256 ICO, jdk.localedata, 10 paper styles, shared baseline grid, selectable ink and font settings, status context menus and click-to-edit. Custom Compose undecorated title bar uses WindowDraggableArea; native Win11 Snap and DPI require physical tests. All features not yet implemented in this stage are explicitly tracked: task and note editor parity, attachment storage, native media device controls, reminders, camera resolution/preview, rich editor and tests. Do not publish partial branch as signed RC5. Version 0.1.5 is reserved for eventual signed RC5; next stable installer must be >=0.1.6.

Data stage: additive schema 2 migration, transactional attachment BLOB storage, 50 MiB per file / 20 items / 200 MiB owner, scoped owner checks, staged imports, atomic task/note save and attachments; migration and rollback tests. RC4 cannot read schema 2: back up RC4 database before upgrading; do not downgrade without restoring backup. Reminder deduplication table added. Full editor and device integration still pending.
