/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.utils.oem.hyperisland

import android.app.Notification
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.widget.RemoteViews
import androidx.annotation.DrawableRes
import androidx.core.app.NotificationCompat
import org.json.JSONArray
import org.json.JSONObject

/**
 * Semantic color intent shared between HyperIsland highlights and Android 16/17
 * Notification.ProgressStyle / Live Updates coloring.
 */
enum class IslandSemanticTone(val fallbackHex: String) {
    NEUTRAL("#4F8CFF"),
    SUCCESS("#2ECC71"),
    WARNING("#F59E0B"),
    DANGER("#EF4444"),
}

/**
 * Native HyperOS chronometer timer payload (ticks inside SystemUI with zero app polling).
 *
 * @param timerType -1 = countdown to [timerWhenMs], 1 = count-up from [timerWhenMs], 0 = paused/frozen.
 */
data class IslandTimerSpec(
    val timerType: Int,
    val timerWhenMs: Long,
    val timerTotalMs: Long? = null,
    val timerSystemCurrentMs: Long = System.currentTimeMillis(),
) {
    fun toJson(): JSONObject =
        JSONObject().apply {
            put("timerType", timerType)
            put("timerWhen", timerWhenMs)
            put("timerTotal", timerTotalMs?.takeIf { it > 0L } ?: timerSystemCurrentMs)
            put("timerSystemCurrent", timerSystemCurrentMs)
        }

    companion object {
        fun countDown(targetEpochMs: Long, totalDurationMs: Long? = null): IslandTimerSpec =
            IslandTimerSpec(
                timerType = -1,
                timerWhenMs = targetEpochMs,
                timerTotalMs = totalDurationMs,
            )

        fun countUp(startEpochMs: Long = System.currentTimeMillis()): IslandTimerSpec =
            IslandTimerSpec(
                timerType = 1,
                timerWhenMs = startEpochMs,
            )
    }
}

data class IslandProgressSpec(
    val progress: Int,
    val max: Int = 100,
    val colorHex: String? = null,
    val colorEndHex: String? = null,
    val bgColorHex: String? = "#33FFFFFF",
    val isCCW: Boolean = false,
    val indeterminate: Boolean = false,
) {
    val normalizedPercent: Int
        get() =
            if (max <= 0) 0 else ((progress.toLong() * 100L) / max.toLong()).toInt().coerceIn(0, 100)
}

data class IslandBackgroundSpec(
    val bgColorHex: String? = null,
    val bgColorDarkHex: String? = null,
    val picBgKey: String? = null,
    val picBgDarkKey: String? = null,
)

data class IslandTextSlot(
    val title: String,
    val content: String? = null,
    val picKey: String? = null,
    val picType: Int = 1,
    val showHighlightColor: Boolean = false,
    val narrowFont: Boolean = false,
)

data class IslandActionSpec(
    val key: String,
    val notificationAction: Notification.Action,
    val title: String? = null,
    val titleColorHex: String? = null,
    val bgColorHex: String? = null,
    val iconPicKey: String? = null,
    val isTextButton: Boolean = false,
)

data class IslandPictureAsset(
    val key: String,
    val icon: Icon,
) {
    val bundleKey: String
        get() = if (key.startsWith(PIC_KEY_PREFIX)) key else "$PIC_KEY_PREFIX$key"

    companion object {
        const val PIC_KEY_PREFIX = "miui.focus.pic_"

        fun fromBitmap(key: String, bitmap: Bitmap): IslandPictureAsset =
            IslandPictureAsset(key = key, icon = Icon.createWithBitmap(bitmap))

        fun fromResource(context: Context, key: String, @DrawableRes resId: Int): IslandPictureAsset =
            IslandPictureAsset(key = key, icon = Icon.createWithResource(context, resId))
    }
}

/**
 * Zero-dependency, full-featured Xiaomi HyperOS 3 / 4+ Focus Notification & HyperIsland payload
 * builder (`miui.focus.param` / `param_v2` / `param_island` / `bgInfo` / `miui.focus.rv` /
 * `miui.focus.param.media`) with integrated Android 16/17 Live Updates promotion support.
 */
class HyperIslandPayloadBuilder(
    private val business: String,
    private val ticker: String,
) {
    private var updatable: Boolean = true
    private var enableFloat: Boolean = false
    private var reopen: Boolean = false
    private var showOnAod: Boolean = true
    private var islandProperty: Int = 1
    private var islandOrder: Boolean = true
    private var dismissible: Boolean = true
    private var priority: Int = 2
    private var highlightColorHex: String? = null
    private var timeoutMs: Long? = null
    private var smallWindowTarget: String? = null
    private var tickerPicKey: String? = null
    private var aodPicKey: String? = null
    private var aodTitle: String? = null

    // Collapsed capsule (smallIslandArea)
    private var smallPicKey: String? = null
    private var smallPicType: Int = 1
    private var smallTitle: String? = null
    private var smallProgress: IslandProgressSpec? = null
    private var smallTimer: IslandTimerSpec? = null

    // Expanded capsule around punch-hole (bigIslandArea)
    private var bigLeft: IslandTextSlot? = null
    private var bigRight: IslandTextSlot? = null
    private var bigRightProgress: IslandProgressSpec? = null
    private var bigRightTimer: IslandTimerSpec? = null

    // Expanded Focus Notification Card (param_v2 root components)
    private var baseTitle: String? = null
    private var baseContent: String? = null
    private var baseSubContent: String? = null
    private var basePicKey: String? = null
    private var baseType: Int = 1

    private var highlightTitle: String? = null
    private var highlightContent: String? = null
    private var highlightSubContent: String? = null
    private var highlightPicKey: String? = null
    private var highlightTimer: IslandTimerSpec? = null

    private var hintTitle: String? = null
    private var hintContent: String? = null
    private var hintType: Int = 1

    private var linearProgress: IslandProgressSpec? = null
    private var backgroundSpec: IslandBackgroundSpec? = null
    private var customRemoteViews: RemoteViews? = null
    private var mediaShareTitle: String? = null
    private var mediaShareContent: String? = null

    // Android 16/17 Live Updates fallback metadata
    private var shortCriticalText: String? = null
    private var semanticTone: IslandSemanticTone = IslandSemanticTone.NEUTRAL
    private var promoteLiveUpdate: Boolean = true

    private val pictures = LinkedHashMap<String, IslandPictureAsset>()
    private val actions = mutableListOf<IslandActionSpec>()

    fun setUpdatable(value: Boolean) = apply { updatable = value }
    fun setEnableFloat(value: Boolean) = apply { enableFloat = value }
    fun setReopen(value: Boolean) = apply { reopen = value }
    fun setShowOnAod(value: Boolean) = apply { showOnAod = value }
    fun setIslandProperty(value: Int) = apply { islandProperty = value }
    fun setIslandOrder(value: Boolean) = apply { islandOrder = value }
    fun setDismissible(value: Boolean) = apply { dismissible = value }
    fun setPriority(value: Int) = apply { priority = value }
    fun setHighlightColor(hex: String?) = apply { highlightColorHex = hex }
    fun setTimeout(durationMs: Long?) = apply { timeoutMs = durationMs?.takeIf { it > 0L } }
    fun setSmallWindowTarget(className: String?) = apply { smallWindowTarget = className?.takeIf { it.isNotBlank() } }
    fun setTickerPic(picKey: String?) = apply { tickerPicKey = picKey }
    fun setAod(title: String?, picKey: String? = null) = apply {
        aodTitle = title
        aodPicKey = picKey
    }

    fun setSmallIsland(
        picKey: String? = null,
        picType: Int = 1,
        title: String? = null,
        progress: IslandProgressSpec? = null,
        timer: IslandTimerSpec? = null,
    ) = apply {
        smallPicKey = picKey
        smallPicType = picType
        smallTitle = title
        smallProgress = progress
        smallTimer = timer
    }

    fun setBigIsland(
        left: IslandTextSlot? = null,
        right: IslandTextSlot? = null,
        rightProgress: IslandProgressSpec? = null,
        rightTimer: IslandTimerSpec? = null,
    ) = apply {
        bigLeft = left
        bigRight = right
        bigRightProgress = rightProgress
        bigRightTimer = rightTimer
    }

    fun setBaseInfo(
        title: String,
        content: String? = null,
        subContent: String? = null,
        picKey: String? = null,
        type: Int = 1,
    ) = apply {
        baseTitle = title
        baseContent = content
        baseSubContent = subContent
        basePicKey = picKey
        baseType = type
    }

    fun setHighlightInfo(
        title: String,
        content: String? = null,
        subContent: String? = null,
        picKey: String? = null,
        timer: IslandTimerSpec? = null,
    ) = apply {
        highlightTitle = title
        highlightContent = content
        highlightSubContent = subContent
        highlightPicKey = picKey
        highlightTimer = timer
    }

    fun setHintInfo(
        title: String,
        content: String? = null,
        type: Int = 1,
    ) = apply {
        hintTitle = title
        hintContent = content
        hintType = type
    }

    fun setLinearProgress(spec: IslandProgressSpec?) = apply { linearProgress = spec }
    fun setBackground(spec: IslandBackgroundSpec?) = apply { backgroundSpec = spec }
    fun setCustomExpandedRemoteViews(remoteViews: RemoteViews?) = apply { customRemoteViews = remoteViews }
    fun setMediaShareData(title: String?, content: String?) = apply {
        mediaShareTitle = title
        mediaShareContent = content
    }

    fun setLiveUpdateFallback(
        shortText: String?,
        tone: IslandSemanticTone = IslandSemanticTone.NEUTRAL,
        promote: Boolean = true,
    ) = apply {
        shortCriticalText = shortText?.trim()?.takeIf { it.isNotEmpty() }
        semanticTone = tone
        promoteLiveUpdate = promote
    }

    fun addPicture(asset: IslandPictureAsset) = apply {
        pictures[asset.bundleKey] = asset
    }

    fun addAction(spec: IslandActionSpec) = apply {
        actions.add(spec)
    }

    fun buildJsonParam(): String {
        val paramV2 = JSONObject().apply {
            put("protocol", 3)
            put("business", business)
            put("ticker", ticker)
            put("updatable", updatable)
            put("enableFloat", enableFloat)
            put("islandFirstFloat", false)
            put("reopen", reopen)
            put("isShowNotification", true)
            put("aodTitle", aodTitle ?: ticker)
            if (showOnAod) {
                aodPicKey?.let { put("aodPic", normalizePicKey(it)) }
            }
            tickerPicKey?.let { put("tickerPic", normalizePicKey(it)) }
            highlightColorHex?.let { put("outEffectColor", it) }
            timeoutMs?.let { put("timeout", it) }
            smallWindowTarget?.let { target ->
                put("smallWindowInfo", JSONObject().apply { put("targetPage", target) })
            }

            if (baseTitle != null) {
                put(
                    "baseInfo",
                    JSONObject().apply {
                        put("type", baseType)
                        put("title", baseTitle)
                        baseContent?.let { put("content", it) }
                        baseSubContent?.let { put("subContent", it) }
                        basePicKey?.let { put("picFunction", normalizePicKey(it)) }
                    },
                )
            }

            if (highlightTitle != null || highlightTimer != null) {
                put(
                    "highlightInfo",
                    JSONObject().apply {
                        highlightTitle?.let { put("title", it) }
                        highlightContent?.let { put("content", it) }
                        highlightSubContent?.let { put("subContent", it) }
                        highlightPicKey?.let { put("picFunction", normalizePicKey(it)) }
                        highlightTimer?.let { put("timerInfo", it.toJson()) }
                        highlightColorHex?.let { put("colorTitle", it) }
                    },
                )
            }

            if (hintTitle != null) {
                put(
                    "hintInfo",
                    JSONObject().apply {
                        put("type", hintType)
                        put("title", hintTitle)
                        hintContent?.let { put("content", it) }
                    },
                )
            }

            linearProgress?.let { prog ->
                put(
                    "progressInfo",
                    JSONObject().apply {
                        put("progress", prog.normalizedPercent)
                        put("colorProgress", prog.colorHex ?: highlightColorHex ?: semanticTone.fallbackHex)
                        prog.colorEndHex?.let { put("colorProgressEnd", it) }
                        prog.bgColorHex?.let { put("colorProgressBg", it) }
                        put("isAutoProgress", false)
                    },
                )
            }

            backgroundSpec?.let { bg ->
                val bgJson = JSONObject()
                bg.bgColorHex?.let { bgJson.put("bgColor", it) }
                bg.bgColorDarkHex?.let { bgJson.put("bgColorDark", it) }
                bg.picBgKey?.let { bgJson.put("picBg", normalizePicKey(it)) }
                bg.picBgDarkKey?.let { bgJson.put("picBgDark", normalizePicKey(it)) }
                if (bgJson.length() > 0) {
                    put("bgInfo", bgJson)
                }
            }

            if (actions.isNotEmpty()) {
                val actionsArray = JSONArray()
                val textButtonsArray = JSONArray()
                actions.forEach { action ->
                    val actionObj = JSONObject().apply {
                        put("type", if (action.isTextButton) 2 else 0)
                        put("action", normalizeActionKey(action.key))
                        action.title?.let { put("actionTitle", it) }
                        action.titleColorHex?.let { put("actionTitleColor", it) }
                        action.bgColorHex?.let { put("actionBgColor", it) }
                        action.iconPicKey?.let { put("actionIcon", normalizePicKey(it)) }
                    }
                    if (action.isTextButton) {
                        textButtonsArray.put(actionObj)
                    } else {
                        actionsArray.put(actionObj)
                    }
                }
                if (actionsArray.length() > 0) put("actions", actionsArray)
                if (textButtonsArray.length() > 0) put("textButton", textButtonsArray)
            }

            put("param_island", buildParamIslandJson())
        }

        return JSONObject().apply {
            put("param_v2", paramV2)
            put("isShowNotification", true)
        }.toString()
    }

    /**
     * Generates the `miui.focus.param.custom` JSON payload required by HyperOS 3/4+ when
     * pairing a custom [RemoteViews] (`miui.focus.rv`) with `param_island` (`bigIslandArea`
     * and `smallIslandArea`).
     */
    fun buildCustomJsonParam(): String =
        JSONObject().apply {
            put("ticker", ticker)
            tickerPicKey?.let { put("tickerPic", normalizePicKey(it)) }
            put("enableFloat", enableFloat)
            put("updatable", updatable)
            put("isShowNotification", true)
            put("islandFirstFloat", false)
            put("reopen", reopen)
            timeoutMs?.let { put("timeout", it) }
            highlightColorHex?.let { put("outEffectColor", it) }
            put("aodTitle", aodTitle ?: ticker)
            if (showOnAod) {
                aodPicKey?.let { put("aodPic", normalizePicKey(it)) }
            }
            put("param_island", buildParamIslandJson())
        }.toString()

    /**
     * Optional companion JSON for `miui.focus.param.media` attached to MediaStyle notifications.
     */
    fun buildMediaExtensionJson(): String? {
        if (mediaShareTitle == null && highlightColorHex == null && smallWindowTarget == null) return null
        return JSONObject().apply {
            put("param_island", buildParamIslandJson())
            highlightColorHex?.let { put("highlightColor", it) }
            if (mediaShareTitle != null) {
                put(
                    "shareData",
                    JSONObject().apply {
                        put("title", mediaShareTitle)
                        mediaShareContent?.let { put("content", it) }
                    },
                )
            }
        }.toString()
    }

    private fun buildParamIslandJson(): JSONObject =
        JSONObject().apply {
            put("islandProperty", islandProperty)
            put("islandPriority", priority)
            put("islandOrder", false)
            put("dismissIsland", !dismissible)
            put("needCloseAnimation", true)
            highlightColorHex?.let { put("highlightColor", it) }
            timeoutMs?.let { put("islandTimeout", (it / 1000L).coerceAtLeast(1L).toInt()) }
            if (mediaShareTitle != null) {
                put(
                    "shareData",
                    JSONObject().apply {
                        put("title", mediaShareTitle)
                        put("content", mediaShareContent.orEmpty())
                        smallPicKey?.let { put("pic", normalizePicKey(it)) }
                        put("shareContent", mediaShareContent ?: mediaShareTitle)
                    },
                )
            }

            // Collapsed split pill (smallIslandArea): strictly combinePicInfo or picInfo
            val smallArea = JSONObject()
            val picInfo =
                smallPicKey?.let { key ->
                    JSONObject().apply {
                        put("type", smallPicType)
                        put("pic", normalizePicKey(key))
                    }
                }
            val progressInfo =
                smallProgress?.let { prog ->
                    JSONObject().apply {
                        put("progress", prog.normalizedPercent)
                        put("colorReach", prog.colorHex ?: highlightColorHex ?: semanticTone.fallbackHex)
                        prog.bgColorHex?.let { put("colorUnReach", it) }
                        put("isCCW", prog.isCCW)
                    }
                }
            if (picInfo != null && progressInfo != null) {
                smallArea.put(
                    "combinePicInfo",
                    JSONObject().apply {
                        put("picInfo", picInfo)
                        put("progressInfo", progressInfo)
                    },
                )
            } else if (picInfo != null) {
                smallArea.put("picInfo", picInfo)
            }
            if (smallArea.length() > 0) {
                put("smallIslandArea", smallArea)
            }

            // Main minimized pill around punch-hole (bigIslandArea):
            // Left = imageTextInfoLeft (type=1); Right = strictly ONE mutually exclusive slot
            val bigArea = JSONObject()
            bigLeft?.let { left ->
                bigArea.put("imageTextInfoLeft", left.toImageTextJson(slotType = 1))
            }
            when {
                bigRightTimer != null -> {
                    bigArea.put(
                        "sameWidthDigitInfo",
                        JSONObject().apply {
                            put("timerInfo", bigRightTimer!!.toJson())
                            bigRight?.title?.takeIf { it.isNotBlank() }?.let { put("content", it) }
                            put("showHighlightColor", true)
                            put("turnAnim", false)
                        },
                    )
                }
                bigRightProgress != null -> {
                    val prog = bigRightProgress!!
                    bigArea.put(
                        "progressTextInfo",
                        JSONObject().apply {
                            put(
                                "progressInfo",
                                JSONObject().apply {
                                    put("progress", prog.normalizedPercent)
                                    put("colorReach", prog.colorHex ?: highlightColorHex ?: semanticTone.fallbackHex)
                                    prog.bgColorHex?.let { put("colorUnReach", it) }
                                    put("isCCW", prog.isCCW)
                                },
                            )
                            bigRight?.let { right ->
                                put(
                                    "textInfo",
                                    JSONObject().apply {
                                        put("title", right.title)
                                        right.content?.let { put("content", it) }
                                        put("showHighlightColor", right.showHighlightColor)
                                    },
                                )
                            }
                        },
                    )
                }
                bigRight != null -> {
                    bigArea.put("imageTextInfoRight", bigRight!!.toImageTextJson(slotType = 2))
                }
            }
            if (bigArea.length() > 0) {
                put("bigIslandArea", bigArea)
            }
        }

    private fun IslandTextSlot.toImageTextJson(slotType: Int): JSONObject =
        JSONObject().apply {
            put("type", slotType)
            picKey?.let { key ->
                put(
                    "picInfo",
                    JSONObject().apply {
                        put("type", picType)
                        put("pic", normalizePicKey(key))
                    },
                )
            }
            put(
                "textInfo",
                JSONObject().apply {
                    put("title", title)
                    content?.let { put("content", it) }
                    put("showHighlightColor", showHighlightColor)
                    if (narrowFont) put("narrowFont", true)
                },
            )
        }

    /**
     * Builds the companion Bundle (`miui.focus.pics`, `miui.focus.actions`, `miui.focus.rv`,
     * `miui.focus.param` or `miui.focus.param.custom`, and optional `miui.focus.param.media`).
     */
    fun buildExtrasBundle(includeCustomRemoteViews: Boolean = true): Bundle =
        Bundle().apply {
            val useCustomDiy = includeCustomRemoteViews && customRemoteViews != null
            if (useCustomDiy) {
                putString(EXTRA_FOCUS_PARAM_CUSTOM, buildCustomJsonParam())
                putString(EXTRA_FOCUS_TICKER, ticker)
                putParcelable(EXTRA_FOCUS_REMOTE_VIEWS, customRemoteViews)
                putParcelable(EXTRA_FOCUS_REMOTE_VIEWS_ISLAND_EXPAND, customRemoteViews)
            } else {
                putString(EXTRA_FOCUS_PARAM, buildJsonParam())
            }
            buildMediaExtensionJson()?.let { putString(EXTRA_FOCUS_PARAM_MEDIA, it) }

            if (pictures.isNotEmpty()) {
                val picsBundle = Bundle()
                pictures.forEach { (bundleKey, asset) ->
                    picsBundle.putParcelable(bundleKey, asset.icon)
                }
                putBundle(EXTRA_FOCUS_PICS, picsBundle)
            }

            if (actions.isNotEmpty()) {
                val actionsBundle = Bundle()
                actions.forEach { action ->
                    actionsBundle.putParcelable(normalizeActionKey(action.key), action.notificationAction)
                }
                putBundle(EXTRA_FOCUS_ACTIONS, actionsBundle)
            }
        }

    /**
     * Applies both Xiaomi HyperIsland extras AND Android 16/17 Live Updates promotion flags
     * onto a [NotificationCompat.Builder].
     */
    fun applyTo(
        builder: NotificationCompat.Builder,
        includeHyperIslandExtras: Boolean = true,
        includeCustomRemoteViews: Boolean = true,
    ): NotificationCompat.Builder {
        if (includeHyperIslandExtras) {
            builder.addExtras(buildExtrasBundle(includeCustomRemoteViews = includeCustomRemoteViews))
        }
        if (promoteLiveUpdate && Build.VERSION.SDK_INT >= 36) {
            applyPromotedLiveUpdateFlags(builder)
        }
        return builder
    }

    /**
     * Applies both Xiaomi HyperIsland extras AND Android 16/17 Live Updates promotion/ProgressStyle
     * onto a platform [Notification.Builder] (used by ExoDownloadService).
     */
    fun applyToPlatform(
        builder: Notification.Builder,
        includeHyperIslandExtras: Boolean = true,
        includeCustomRemoteViews: Boolean = false,
        useProgressStyle: Boolean = false,
    ): Notification.Builder {
        if (includeHyperIslandExtras) {
            builder.addExtras(buildExtrasBundle(includeCustomRemoteViews = includeCustomRemoteViews))
        }
        if (promoteLiveUpdate && Build.VERSION.SDK_INT >= 36) {
            runCatching {
                val extras = Bundle().apply {
                    putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true)
                }
                builder.addExtras(extras)
                shortCriticalText?.let { text ->
                    builder.setShortCriticalText(text.take(MAX_SHORT_CRITICAL_TEXT_LEN))
                }
                if (useProgressStyle) {
                    linearProgress?.let { prog ->
                        val style =
                            Notification.ProgressStyle()
                                .setProgress(prog.normalizedPercent)
                                .setProgressIndeterminate(prog.indeterminate)
                                .setStyledByProgress(true)
                        val segmentColor =
                            runCatching {
                                android.graphics.Color.parseColor(prog.colorHex ?: semanticTone.fallbackHex)
                            }.getOrDefault(android.graphics.Color.parseColor(semanticTone.fallbackHex))
                        style.addProgressSegment(
                            Notification.ProgressStyle.Segment(100).setColor(segmentColor),
                        )
                        builder.setStyle(style)
                    }
                }
            }
        }
        return builder
    }

    private fun applyPromotedLiveUpdateFlags(builder: NotificationCompat.Builder) {
        runCatching {
            val promotedExtras = Bundle().apply {
                putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true)
            }
            builder.addExtras(promotedExtras)
            shortCriticalText?.let { text ->
                builder.setShortCriticalText(text.take(MAX_SHORT_CRITICAL_TEXT_LEN))
            }
        }
    }

    companion object {
        const val EXTRA_FOCUS_PARAM = "miui.focus.param"
        const val EXTRA_FOCUS_PARAM_CUSTOM = "miui.focus.param.custom"
        const val EXTRA_FOCUS_PARAM_MEDIA = "miui.focus.param.media"
        const val EXTRA_FOCUS_TICKER = "miui.focus.ticker"
        const val EXTRA_FOCUS_PICS = "miui.focus.pics"
        const val EXTRA_FOCUS_ACTIONS = "miui.focus.actions"
        const val EXTRA_FOCUS_REMOTE_VIEWS = "miui.focus.rv"
        const val EXTRA_FOCUS_REMOTE_VIEWS_ISLAND_EXPAND = "miui.focus.rv.island.expand"
        const val ACTION_KEY_PREFIX = "miui.focus.action_"
        const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"
        private const val MAX_SHORT_CRITICAL_TEXT_LEN = 18

        fun normalizePicKey(key: String): String =
            if (key.startsWith(IslandPictureAsset.PIC_KEY_PREFIX)) {
                key
            } else {
                "${IslandPictureAsset.PIC_KEY_PREFIX}$key"
            }

        fun normalizeActionKey(key: String): String =
            if (key.startsWith(ACTION_KEY_PREFIX)) key else "$ACTION_KEY_PREFIX$key"
    }
}
