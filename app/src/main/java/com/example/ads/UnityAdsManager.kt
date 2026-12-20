package com.example.ads

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.unity3d.ads.IUnityAdsInitializationListener
import com.unity3d.ads.IUnityAdsLoadListener
import com.unity3d.ads.IUnityAdsShowListener
import com.unity3d.ads.UnityAds
import com.unity3d.ads.UnityAdsShowOptions
import com.unity3d.services.banners.BannerErrorInfo
import com.unity3d.services.banners.BannerView
import com.unity3d.services.banners.UnityBannerSize
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

object UnityAdsManager {

    private const val TAG = "UnityAdsManager"

    // User-configured Unity Ads identifiers
    const val GAME_ID = "800544885"
    const val BANNER_PLACEMENT_ID = "BP_Banner_Android"
    const val INTERSTITIAL_PLACEMENT_ID = "BP_Interstitial_Android"

    private const val TEST_MODE = false
    private const val INTERSTITIAL_COOLDOWN_MS = 75_000L // 75s between interstitial impressions
    private const val RETRY_DELAY_MS = 15_000L

    private val mainHandler = Handler(Looper.getMainLooper())

    private val _isInitialized = MutableStateFlow(false)
    val isInitialized: StateFlow<Boolean> = _isInitialized.asStateFlow()

    @Volatile
    private var isInitializing = false

    @Volatile
    private var isInterstitialLoaded = false

    @Volatile
    private var isInterstitialLoading = false

    @Volatile
    private var isInterstitialShowing = false

    @Volatile
    private var lastInterstitialShownAt = 0L

    fun initialize(context: Context) {
        if (_isInitialized.value || isInitializing) return
        if (UnityAds.isInitialized) {
            _isInitialized.value = true
            preloadInterstitial()
            return
        }

        isInitializing = true
        val appContext = context.applicationContext
        UnityAds.initialize(
            appContext,
            GAME_ID,
            TEST_MODE,
            object : IUnityAdsInitializationListener {
                override fun onInitializationComplete() {
                    Log.d(TAG, "Unity Ads initialized (Game ID: $GAME_ID)")
                    isInitializing = false
                    _isInitialized.value = true
                    preloadInterstitial()
                }

                override fun onInitializationFailed(
                    error: UnityAds.UnityAdsInitializationError?,
                    message: String?
                ) {
                    Log.w(TAG, "Unity Ads init failed: $error — $message")
                    isInitializing = false
                    mainHandler.postDelayed({ initialize(appContext) }, RETRY_DELAY_MS)
                }
            }
        )
    }

    fun preloadInterstitial() {
        if (!_isInitialized.value || isInterstitialLoaded || isInterstitialLoading) return
        isInterstitialLoading = true
        UnityAds.load(
            INTERSTITIAL_PLACEMENT_ID,
            object : IUnityAdsLoadListener {
                override fun onUnityAdsAdLoaded(placementId: String?) {
                    Log.d(TAG, "Interstitial loaded: $placementId")
                    isInterstitialLoading = false
                    isInterstitialLoaded = true
                }

                override fun onUnityAdsFailedToLoad(
                    placementId: String?,
                    error: UnityAds.UnityAdsLoadError?,
                    message: String?
                ) {
                    Log.w(TAG, "Interstitial load failed: $error — $message")
                    isInterstitialLoading = false
                    isInterstitialLoaded = false
                    mainHandler.postDelayed({ preloadInterstitial() }, RETRY_DELAY_MS)
                }
            }
        )
    }

    fun showInterstitialIfReady(activity: Activity?, ignoreCooldown: Boolean = false): Boolean {
        if (activity == null || activity.isFinishing || activity.isDestroyed) return false
        if (!_isInitialized.value || isInterstitialShowing) return false

        val now = System.currentTimeMillis()
        if (!ignoreCooldown && (now - lastInterstitialShownAt) < INTERSTITIAL_COOLDOWN_MS) {
            return false
        }

        if (!isInterstitialLoaded) {
            preloadInterstitial()
            return false
        }

        isInterstitialShowing = true
        UnityAds.show(
            activity,
            INTERSTITIAL_PLACEMENT_ID,
            UnityAdsShowOptions(),
            object : IUnityAdsShowListener {
                override fun onUnityAdsShowFailure(
                    placementId: String?,
                    error: UnityAds.UnityAdsShowError?,
                    message: String?
                ) {
                    Log.w(TAG, "Interstitial show failed: $error — $message")
                    isInterstitialShowing = false
                    isInterstitialLoaded = false
                    preloadInterstitial()
                }

                override fun onUnityAdsShowStart(placementId: String?) {
                    Log.d(TAG, "Interstitial started: $placementId")
                    lastInterstitialShownAt = System.currentTimeMillis()
                }

                override fun onUnityAdsShowClick(placementId: String?) {
                    Log.d(TAG, "Interstitial clicked: $placementId")
                }

                override fun onUnityAdsShowComplete(
                    placementId: String?,
                    state: UnityAds.UnityAdsShowCompletionState?
                ) {
                    Log.d(TAG, "Interstitial complete: $state")
                    isInterstitialShowing = false
                    isInterstitialLoaded = false
                    lastInterstitialShownAt = System.currentTimeMillis()
                    preloadInterstitial()
                }
            }
        )
        return true
    }
}

tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
fun UnityBannerAdBar(
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    var initialized by remember { mutableStateOf(UnityAdsManager.isInitialized.value) }

    LaunchedEffect(Unit) {
        UnityAdsManager.initialize(context)
        UnityAdsManager.isInitialized.collect { ready ->
            initialized = ready
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .border(width = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
            .navigationBarsPadding()
            .height(54.dp)
            .testTag("unity_banner_ad_container"),
        contentAlignment = Alignment.Center
    ) {
        if (initialized && activity != null) {
            AndroidView(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                factory = { ctx ->
                    val container = FrameLayout(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        )
                    }
                    val bannerView = BannerView(
                        activity,
                        UnityAdsManager.BANNER_PLACEMENT_ID,
                        UnityBannerSize(320, 50)
                    )
                    bannerView.listener = object : BannerView.IListener {
                        private val handler = Handler(Looper.getMainLooper())
                        override fun onBannerLoaded(bannerAdView: BannerView?) {
                            Log.d("UnityBanner", "Banner loaded: ${UnityAdsManager.BANNER_PLACEMENT_ID}")
                        }

                        override fun onBannerShown(bannerAdView: BannerView?) {
                            Log.d("UnityBanner", "Banner shown")
                        }

                        override fun onBannerClick(bannerAdView: BannerView?) {
                            Log.d("UnityBanner", "Banner clicked")
                        }

                        override fun onBannerFailedToLoad(
                            bannerAdView: BannerView?,
                            errorInfo: BannerErrorInfo?
                        ) {
                            Log.w("UnityBanner", "Banner load failed: ${errorInfo?.errorMessage}")
                            handler.postDelayed({
                                if (!activity.isFinishing && !activity.isDestroyed) {
                                    bannerAdView?.load()
                                }
                            }, 15_000L)
                        }

                        override fun onBannerLeftApplication(bannerAdView: BannerView?) {}
                    }
                    val bannerParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        gravity = android.view.Gravity.CENTER
                    }
                    container.addView(bannerView, bannerParams)
                    bannerView.load()
                    container
                },
                onRelease = { container ->
                    for (i in 0 until container.childCount) {
                        val child = container.getChildAt(i)
                        if (child is BannerView) {
                            child.destroy()
                        }
                    }
                    container.removeAllViews()
                }
            )
        }
    }
}
