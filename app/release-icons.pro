# Only prune unused Compose icon classes. Preserve the rest of the release, including
# class names referenced by existing WorkManager jobs, Room databases and backups.
-dontobfuscate
-dontoptimize
-keep class !androidx.compose.material.icons.**,** { *; }
