package dev.delicate.plugin.api

/** Plugin classes may extend or implement this. */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class PluginExtensible

/** Plugin code may construct this with `new`. */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class PluginConstructible

/** Using this needs [value] in the plugin manifest. */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY_GETTER, AnnotationTarget.FIELD)
@Retention(AnnotationRetention.RUNTIME)
annotation class RequiresPermission(
    val value: String,
)
