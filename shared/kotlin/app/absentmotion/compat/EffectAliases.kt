package app.absentmotion.compat

/** Property names that changed between AbsentMotion releases but still
 *  describe the same control. Only unambiguous renames belong here; extra
 *  upstream controls stay untouched so an import never loses data. */
internal object EffectAliases {
    fun target(key: String, name: String): String? = when (key) {
        "wavewarp" -> when (name) {
            "warp" -> "warpAngle"
            "crossMagnitude" -> "magnitude2"
            "crossSpacing" -> "spacing2"
            else -> null
        }
        "threshold" -> if (name == "feather") "softness" else null
        "spotcolor" -> if (name == "sat") "saturation" else null
        "replacecolor" -> when (name) {
            "tolerance" -> "threshold"
            "softness" -> "feather"
            else -> null
        }
        "innerblur" -> if (name == "iterations") "iter" else null
        "radialblur" -> if (name == "zoom") "amount" else null
        "zoomstreaks" -> if (name == "zoom") "strength" else null
        "ribbon" -> when (name) {
            "amplitude" -> "magnitude"
            "waves" -> "frequency"
            "shift" -> "offset"
            "soften" -> "smoothing"
            "tilt" -> "angle"
            else -> null
        }
        else -> null
    }
}