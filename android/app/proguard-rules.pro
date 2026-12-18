# kotlinx.serialization keeps generated serializers through its own consumer rules.
# The bundled SQLite driver loads its JNI library by name.
-keep class androidx.sqlite.driver.bundled.** { *; }
