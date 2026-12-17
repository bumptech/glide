@file:OptIn(ExperimentalGlideComposeApi::class, InternalGlideApi::class)

package com.bumptech.glide.integration.compose

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.testing.TestLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.Glide
import com.bumptech.glide.integration.compose.test.GlideComposeRule
import com.bumptech.glide.integration.compose.test.assertDisplays
import com.bumptech.glide.integration.compose.test.bitmapSize
import com.bumptech.glide.integration.compose.test.dpToPixels
import com.bumptech.glide.integration.compose.test.expectDisplayedDrawable
import com.bumptech.glide.integration.compose.test.expectDisplayedDrawableSize
import com.bumptech.glide.integration.compose.test.expectNoDrawable
import com.bumptech.glide.integration.compose.test.expectSameInstance
import com.bumptech.glide.integration.ktx.ImmediateGlideSize
import com.bumptech.glide.integration.ktx.InternalGlideApi
import com.bumptech.glide.integration.ktx.Size
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.load.engine.executor.GlideIdlingResourceInit
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.junit.Rule
import org.junit.Test

class GlideImageTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    @get:Rule val glideComposeRule = GlideComposeRule()

    @Test
    fun glideImage_noModifierSize_resourceDrawable_displaysDrawable() {
        val description = "test"
        val resourceId = android.R.drawable.star_big_on
        glideComposeRule.setContent {
            GlideImage(model = resourceId, contentDescription = description)
        }

        glideComposeRule.waitForIdle()

        val expectedSize = resourceId.bitmapSize()
        glideComposeRule
            .onNodeWithContentDescription(description)
            .assert(expectDisplayedDrawableSize(expectedSize))
    }

    @Test
    fun glideImage_withSizeLargerThanImage_noTransformSet_doesNotUpscaleImage() {
        val description = "test"
        val resourceId = android.R.drawable.star_big_on
        glideComposeRule.setContent {
            GlideImage(
                model = resourceId,
                contentDescription = description,
                modifier = Modifier.size(300.dp, 300.dp),
            )
        }

        glideComposeRule.waitForIdle()

        val expectedSize = resourceId.bitmapSize()
        glideComposeRule
            .onNodeWithContentDescription(description)
            .assert(expectDisplayedDrawableSize(expectedSize))
    }

    @Test
    fun glideImage_withChangingModel_refreshes() {
        val description = "test"

        val firstDrawable: Drawable =
            requireNotNull(context.getDrawable(android.R.drawable.star_big_off))
        val secondDrawable: Drawable =
            requireNotNull(context.getDrawable(android.R.drawable.star_big_on))

        glideComposeRule.setContent {
            val model = remember { mutableStateOf(firstDrawable) }

            fun swapModel() {
                model.value = secondDrawable
            }

            Column {
                TextButton(onClick = ::swapModel) { Text(text = "Swap") }
                GlideImage(
                    model = model.value,
                    modifier = Modifier.size(100.dp),
                    contentDescription = description,
                )
            }
        }

        glideComposeRule.waitForIdle()
        glideComposeRule.onNodeWithText("Swap").performClick()
        glideComposeRule.waitForIdle()

        glideComposeRule
            .onNodeWithContentDescription(description)
            .assert(expectDisplayedDrawable(secondDrawable))
    }

    @Test
    fun glideImage_withSizeLargerThanImage_upscaleTransformSet_upscalesImage() {
        val viewDimension = 300
        val description = "test"
        val sizeRef = AtomicReference<Size>()
        glideComposeRule.setContent {
            GlideImage(
                model = android.R.drawable.star_big_on,
                requestBuilderTransform = { it.fitCenter() },
                contentDescription = description,
                modifier = Modifier.size(viewDimension.dp, viewDimension.dp),
            )

            with(LocalDensity.current) {
                val pixels = viewDimension.dp.roundToPx()
                sizeRef.set(Size(pixels, pixels))
            }
        }

        glideComposeRule.waitForIdle()

        val pixels = sizeRef.get()
        glideComposeRule
            .onNodeWithContentDescription(description)
            .assert(expectDisplayedDrawableSize(pixels))
    }

    @Test
    fun glideImage_withThumbnail_prefersFullSizeImage() {
        val description = "test"
        val thumbnailDrawable = context.getDrawable(android.R.drawable.star_big_off)
        val fullsizeDrawable = context.getDrawable(android.R.drawable.star_big_on)

        glideComposeRule.setContent {
            GlideImage(
                model = fullsizeDrawable,
                requestBuilderTransform = {
                    it.thumbnail(Glide.with(context).load(thumbnailDrawable))
                },
                contentDescription = description,
            )
        }

        glideComposeRule.waitForIdle()
        glideComposeRule
            .onNodeWithContentDescription(description)
            .assert(expectDisplayedDrawable(fullsizeDrawable))
    }

    @Test
    fun glideImage_withZeroSize_doesNotStartLoad() {
        val description = "test"
        glideComposeRule.setContent {
            Box(modifier = Modifier.size(0.dp)) {
                GlideImage(model = android.R.drawable.star_big_on, contentDescription = description)
            }
        }
        glideComposeRule.waitForIdle()
        glideComposeRule.onNodeWithContentDescription(description).assertDisplays(null)
    }

    @Test
    fun glideImage_withNegativeSize_doesNotStartLoad() {
        val description = "test"
        glideComposeRule.setContent {
            Box(modifier = Modifier.size((-10).dp)) {
                GlideImage(model = android.R.drawable.star_big_on, contentDescription = description)
            }
        }
        glideComposeRule.waitForIdle()
        glideComposeRule.onNodeWithContentDescription(description).assertDisplays(null)
    }

    @Test
    fun glideImage_withZeroWidth_validHeight_doesNotStartLoad() {
        val description = "test"
        glideComposeRule.setContent {
            Box(modifier = Modifier.size(0.dp, 10.dp)) {
                GlideImage(model = android.R.drawable.star_big_on, contentDescription = description)
            }
        }
        glideComposeRule.waitForIdle()
        glideComposeRule.onNodeWithContentDescription(description).assertDisplays(null)
    }

    @Test
    fun glideImage_withValidWidth_zeroHeight_doesNotStartLoad() {
        val description = "test"
        glideComposeRule.setContent {
            Box(modifier = Modifier.size(10.dp, 0.dp)) {
                GlideImage(model = android.R.drawable.star_big_on, contentDescription = description)
            }
        }
        glideComposeRule.waitForIdle()
        glideComposeRule.onNodeWithContentDescription(description).assertDisplays(null)
    }

    @Test
    fun glideImage_withZeroSize_thenValidSize_startsLoadWithValidSize() {
        val description = "test"
        val resourceId = android.R.drawable.star_big_on
        val validSizeDp = 10
        glideComposeRule.setContent {
            val currentSize = remember { mutableStateOf(0.dp) }
            fun swapSize() {
                currentSize.value = validSizeDp.dp
            }

            TextButton(onClick = ::swapSize) { Text(text = "Swap") }
            Box(modifier = Modifier.size(currentSize.value)) {
                GlideImage(model = resourceId, contentDescription = description)
            }
        }
        glideComposeRule.waitForIdle()
        glideComposeRule.onNodeWithText("Swap").performClick()
        glideComposeRule.waitForIdle()

        glideComposeRule
            .onNodeWithContentDescription(description)
            .assert(
                expectDisplayedDrawableSize(
                    Size(validSizeDp.dpToPixels(), validSizeDp.dpToPixels())
                )
            )
    }

    @Test
    fun glideImage_withZeroSize_thenMultipleValidSizes_startsLoadWithFirstValidSize() {
        val description = "test"
        val currentSize = mutableStateOf(0.dp)
        glideComposeRule.setContent {
            Box(modifier = Modifier.size(currentSize.value)) {
                GlideImage(model = android.R.drawable.star_big_on, contentDescription = description)
            }
        }

        currentSize.setSizesAndWaitForIdle(10, 20, 30, 40)

        glideComposeRule
            .onNodeWithContentDescription(description)
            .assert(expectDisplayedDrawableSize(Size(10.dpToPixels(), 10.dpToPixels())))
    }

    @Test
    fun glideImage_withSuccessfulResource_callsOnResourceReadyOnce() {
        val onResourceReadyCounter = AtomicInteger()
        val requestListener = countingRequestListener(onResourceReadyCounter)

        glideComposeRule.setContent {
            GlideImage(model = android.R.drawable.star_big_on, contentDescription = "") {
                it.listener(requestListener)
            }
        }

        glideComposeRule.waitForIdle()

        assertThat(onResourceReadyCounter.get()).isEqualTo(1)
    }

    @Test
    fun glideImage_lifecyclePaused_experimentEnabled_retainsDrawable() {
        val resourceId = android.R.drawable.star_big_on
        val description = "test"
        initGlideWithClearOnStop(enabled = true)
        val lifecycleOwner =
            setGlideImageWithLifecycle(resourceId = resourceId, description = description)

        lifecycleOwner.handleLifecycleEventAndWaitForIdle(Lifecycle.Event.ON_PAUSE)

        assertDisplaysResource(description, resourceId)
    }

    @Test
    fun glideImage_lifecycleStopped_experimentEnabled_clearsDrawable() {
        val resourceId = android.R.drawable.star_big_on
        val description = "test"
        initGlideWithClearOnStop(enabled = true)
        val lifecycleOwner =
            setGlideImageWithLifecycle(resourceId = resourceId, description = description)

        lifecycleOwner.handleLifecycleEventAndWaitForIdle(Lifecycle.Event.ON_STOP)

        glideComposeRule.onNodeWithContentDescription(description).assert(expectNoDrawable())
    }

    @Test
    fun glideImage_lifecycleStartedAfterStop_experimentEnabled_reloadsDrawable() {
        val resourceId = android.R.drawable.star_big_on
        val description = "test"
        val onResourceReadyCounter = AtomicInteger()
        initGlideWithClearOnStop(enabled = true)
        val lifecycleOwner =
            setGlideImageWithLifecycle(
                resourceId = resourceId,
                description = description,
                onResourceReadyCounter = onResourceReadyCounter,
            )
        lifecycleOwner.handleLifecycleEventAndWaitForIdle(Lifecycle.Event.ON_STOP)

        lifecycleOwner.handleLifecycleEventAndWaitForIdle(Lifecycle.Event.ON_START)

        assertDisplaysResource(description, resourceId)
        assertThat(onResourceReadyCounter.get()).isEqualTo(2)
    }

    @Test
    fun glideImage_lifecycleStopped_experimentDisabled_retainsDrawable() {
        val resourceId = android.R.drawable.star_big_on
        val description = "test"
        initGlideWithClearOnStop(enabled = false)
        val lifecycleOwner =
            setGlideImageWithLifecycle(resourceId = resourceId, description = description)

        lifecycleOwner.handleLifecycleEventAndWaitForIdle(Lifecycle.Event.ON_STOP)

        assertDisplaysResource(description, resourceId)
    }

    @Test
    fun glideImage_rememberedWhileStopped_experimentEnabled_doesNotLoadUntilStarted() {
        val resourceId = android.R.drawable.star_big_on
        val description = "test"
        val onResourceReadyCounter = AtomicInteger()
        initGlideWithClearOnStop(enabled = true)
        val lifecycleOwner =
            setGlideImageWithLifecycle(
                resourceId = resourceId,
                description = description,
                initialState = Lifecycle.State.CREATED,
                onResourceReadyCounter = onResourceReadyCounter,
            )
        glideComposeRule.onNodeWithContentDescription(description).assert(expectNoDrawable())

        lifecycleOwner.handleLifecycleEventAndWaitForIdle(Lifecycle.Event.ON_START)

        assertDisplaysResource(description, resourceId)
        assertThat(onResourceReadyCounter.get()).isEqualTo(1)
    }

    @Test
    fun glideImage_childLifecycleStoppedWhileActivityStarted_experimentEnabled_retainsDrawable() {
        val resourceId = android.R.drawable.star_big_on
        val description = "test"
        initGlideWithClearOnStop(enabled = true)
        val childLifecycleOwner =
            setGlideImageWithLifecycle(resourceId, description, localContext = null)

        childLifecycleOwner.handleLifecycleEventAndWaitForIdle(Lifecycle.Event.ON_STOP)

        assertDisplaysResource(description, resourceId)
    }

    @Test
    fun glideImage_childLifecycleStoppedWhileActivityStarted_experimentEnabled_stopsAnimatableDrawable() {
        val description = "test"
        val animatableDrawable = TestAnimatableDrawable()
        initGlideWithClearOnStop(enabled = true)
        val childLifecycleOwner =
            setGlideImageWithModelAndLifecycle(
                model = animatableDrawable,
                description = description,
                modifier = Modifier.size(100.dp),
                localContext = null,
            )

        glideComposeRule.onNodeWithContentDescription(description)
            .assert(expectSameInstance(animatableDrawable))
        assertThat(animatableDrawable.isRunning).isTrue()

        childLifecycleOwner.handleLifecycleEventAndWaitForIdle(Lifecycle.Event.ON_STOP)

        glideComposeRule.onNodeWithContentDescription(description)
            .assert(expectSameInstance(animatableDrawable))
        assertThat(animatableDrawable.isRunning).isFalse()

        childLifecycleOwner.handleLifecycleEventAndWaitForIdle(Lifecycle.Event.ON_START)

        assertThat(animatableDrawable.isRunning).isTrue()
    }

    @Test
    fun glideImage_childLifecycleCreatedWhileActivityStarted_experimentEnabled_loadsPausedAnimatable() {
        val description = "test"
        val animatableDrawable = TestAnimatableDrawable()
        initGlideWithClearOnStop(enabled = true)
        val childLifecycleOwner =
            setGlideImageWithModelAndLifecycle(
                model = animatableDrawable,
                description = description,
                modifier = Modifier.size(100.dp),
                initialState = Lifecycle.State.CREATED,
                localContext = null,
            )

        glideComposeRule
            .onNodeWithContentDescription(description)
            .assert(expectSameInstance(animatableDrawable))
        assertThat(animatableDrawable.isRunning).isFalse()

        childLifecycleOwner.handleLifecycleEventAndWaitForIdle(Lifecycle.Event.ON_START)

        assertThat(animatableDrawable.isRunning).isTrue()
    }

    @Test
    fun glideImage_activityStoppedInWrappedContext_experimentEnabled_clearsAndReloadsOnStart() {
        val resourceId = android.R.drawable.star_big_on
        val description = "test"
        val activityLifecycleOwner = TestLifecycleOwner(Lifecycle.State.RESUMED)
        val wrappedContext: Context =
            glideComposeRule.runOnIdle {
                ContextWrapper(LifecycleOwnerActivity(context, activityLifecycleOwner))
            }
        val onResourceReadyCounter = AtomicInteger()
        initGlideWithClearOnStop(enabled = true)
        val childLifecycleOwner =
            setGlideImageWithLifecycle(
                resourceId = resourceId,
                description = description,
                localContext = wrappedContext,
                onResourceReadyCounter = onResourceReadyCounter,
            )

        childLifecycleOwner.handleLifecycleEventAndWaitForIdle(Lifecycle.Event.ON_STOP)

        assertDisplaysResource(description, resourceId)

        activityLifecycleOwner.handleLifecycleEventAndWaitForIdle(Lifecycle.Event.ON_STOP)

        glideComposeRule.onNodeWithContentDescription(description).assert(expectNoDrawable())

        activityLifecycleOwner.handleLifecycleEventAndWaitForIdle(Lifecycle.Event.ON_START)

        assertDisplaysResource(description, resourceId)
        assertThat(onResourceReadyCounter.get()).isEqualTo(2)
    }

    @Test
    fun glideImage_selfReferentialContextWrapper_experimentEnabled_fallsBackToLocalLifecycleOwner() {
        val resourceId = android.R.drawable.star_big_on
        val description = "test"
        initGlideWithClearOnStop(enabled = true)
        Glide.with(context)
        val selfReferentialContext = SelfReferentialContextWrapper(context)
        val lifecycleOwner =
            setGlideImageWithLifecycle(resourceId, description, localContext = selfReferentialContext)

        lifecycleOwner.handleLifecycleEventAndWaitForIdle(Lifecycle.Event.ON_STOP)

        glideComposeRule.onNodeWithContentDescription(description).assert(expectNoDrawable())
    }

    @Test
    fun glidePainter_onForgottenWithDistinctLifecycles_experimentEnabled_cancelsChildJobs() {
        initGlideWithClearOnStop(enabled = true)
        val parentJob = Job()
        val painter = glideComposeRule.runOnIdle {
            GlidePainter(
                Glide.with(context).load(android.R.drawable.star_big_on),
                ImmediateGlideSize(Size(10, 10)),
                CoroutineScope(parentJob),
                TestLifecycleOwner(Lifecycle.State.RESUMED),
                TestLifecycleOwner(Lifecycle.State.RESUMED),
            ).apply { onRemembered() }
        }
        glideComposeRule.waitForIdle()
        val supervisorJob = parentJob.children.single()
        assertThat(supervisorJob.children.toList()).isNotEmpty()

        glideComposeRule.runOnIdle { painter.onForgotten() }
        glideComposeRule.waitForIdle()

        assertThat(supervisorJob.children.toList()).isEmpty()
        parentJob.cancel()
    }

    @Test
    fun glidePainter_onForgotten_experimentDisabled_cancelsChildJobs() {
        initGlideWithClearOnStop(enabled = false)
        val parentJob = Job()
        val painter = glideComposeRule.runOnIdle {
            GlidePainter(
                Glide.with(context).load(android.R.drawable.star_big_on),
                ImmediateGlideSize(Size(10, 10)),
                CoroutineScope(parentJob),
                TestLifecycleOwner(Lifecycle.State.RESUMED),
            ).apply { onRemembered() }
        }
        glideComposeRule.waitForIdle()
        val supervisorJob = parentJob.children.single()
        assertThat(supervisorJob.children.toList()).isNotEmpty()

        glideComposeRule.runOnIdle { painter.onForgotten() }
        glideComposeRule.waitForIdle()

        assertThat(parentJob.children.toList()).containsExactly(supervisorJob)
        assertThat(supervisorJob.children.toList()).isEmpty()
        parentJob.cancel()
    }

    @Test
    fun glidePainter_onAbandoned_experimentDisabled_cancelsChildJobs() {
        initGlideWithClearOnStop(enabled = false)
        val parentJob = Job()
        val painter = glideComposeRule.runOnIdle {
            GlidePainter(
                Glide.with(context).load(android.R.drawable.star_big_on),
                ImmediateGlideSize(Size(10, 10)),
                CoroutineScope(parentJob),
                TestLifecycleOwner(Lifecycle.State.RESUMED),
            )
        }
        glideComposeRule.waitForIdle()
        val supervisorJob = parentJob.children.single()

        glideComposeRule.runOnIdle { painter.onAbandoned() }
        glideComposeRule.waitForIdle()

        assertThat(parentJob.children.toList()).containsExactly(supervisorJob)
        assertThat(supervisorJob.children.toList()).isEmpty()
        parentJob.cancel()
    }

    @Test
    fun glidePainter_reRememberedAfterForgotten_experimentDisabled_restartsAnimatableLifecycle() {
        initGlideWithClearOnStop(enabled = false)
        val parentJob = Job()
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.RESUMED)
        val animatableDrawable = TestAnimatableDrawable()
        val painter = glideComposeRule.runOnIdle {
            GlidePainter(
                Glide.with(context).load(animatableDrawable),
                ImmediateGlideSize(Size(10, 10)),
                CoroutineScope(parentJob),
                lifecycleOwner,
            ).apply { onRemembered() }
        }
        glideComposeRule.waitForIdle()
        val supervisorJob = parentJob.children.single()
        assertThat(animatableDrawable.isRunning).isTrue()

        glideComposeRule.runOnIdle { painter.onForgotten() }
        glideComposeRule.waitForIdle()
        assertThat(supervisorJob.children.toList()).isEmpty()
        assertThat(animatableDrawable.isRunning).isFalse()

        glideComposeRule.runOnIdle { painter.onRemembered() }
        glideComposeRule.waitForIdle()
        assertThat(supervisorJob.children.toList()).isNotEmpty()
        assertThat(animatableDrawable.isRunning).isTrue()

        lifecycleOwner.handleLifecycleEventAndWaitForIdle(Lifecycle.Event.ON_STOP)
        assertThat(animatableDrawable.isRunning).isFalse()

        lifecycleOwner.handleLifecycleEventAndWaitForIdle(Lifecycle.Event.ON_START)
        assertThat(animatableDrawable.isRunning).isTrue()

        glideComposeRule.runOnIdle { painter.onForgotten() }
        glideComposeRule.waitForIdle()
        assertThat(supervisorJob.children.toList()).isEmpty()
        parentJob.cancel()
    }

    private fun initGlideWithClearOnStop(enabled: Boolean) {
        Glide.tearDown()
        GlideIdlingResourceInit.initGlide(glideComposeRule) {
            it.experimentalSetClearGlidePainterOnStop(enabled)
        }
    }

    private fun setGlideImageWithLifecycle(
        resourceId: Int,
        description: String,
        initialState: Lifecycle.State = Lifecycle.State.RESUMED,
        localContext: Context? = context,
        onResourceReadyCounter: AtomicInteger? = null,
    ): TestLifecycleOwner =
        setGlideImageWithModelAndLifecycle(
            model = resourceId,
            description = description,
            initialState = initialState,
            localContext = localContext,
            onResourceReadyCounter = onResourceReadyCounter,
        )

    private fun setGlideImageWithModelAndLifecycle(
        model: Any?,
        description: String,
        modifier: Modifier = Modifier,
        initialState: Lifecycle.State = Lifecycle.State.RESUMED,
        localContext: Context? = context,
        onResourceReadyCounter: AtomicInteger? = null,
    ): TestLifecycleOwner {
        val lifecycleOwner = TestLifecycleOwner(initialState)
        glideComposeRule.setContent {
            val effectiveContext = localContext ?: LocalContext.current
            CompositionLocalProvider(
                LocalContext provides effectiveContext,
                LocalLifecycleOwner provides lifecycleOwner,
            ) {
                GlideImage(model = model, contentDescription = description, modifier = modifier) {
                    builder ->
                    if (onResourceReadyCounter != null) {
                        builder.listener(countingRequestListener(onResourceReadyCounter))
                    } else {
                        builder
                    }
                }
            }
        }
        glideComposeRule.waitForIdle()
        return lifecycleOwner
    }

    private fun MutableState<Dp>.setSizesAndWaitForIdle(vararg sizesDp: Int) {
        for (sizeDp in sizesDp) {
            glideComposeRule.runOnIdle { value = sizeDp.dp }
            glideComposeRule.waitForIdle()
        }
    }

    private fun TestLifecycleOwner.handleLifecycleEventAndWaitForIdle(event: Lifecycle.Event) {
        glideComposeRule.runOnIdle { handleLifecycleEvent(event) }
        glideComposeRule.waitForIdle()
    }

    private fun assertDisplaysResource(description: String, resourceId: Int) {
        glideComposeRule
            .onNodeWithContentDescription(description)
            .assert(expectDisplayedDrawableSize(resourceId.bitmapSize()))
    }

    private fun countingRequestListener(counter: AtomicInteger): RequestListener<Drawable> =
        object : RequestListener<Drawable> {
            override fun onLoadFailed(
                e: GlideException?,
                model: Any?,
                target: Target<Drawable>?,
                isFirstResource: Boolean,
            ): Boolean {
                throw UnsupportedOperationException()
            }

            override fun onResourceReady(
                resource: Drawable?,
                model: Any?,
                target: Target<Drawable>?,
                dataSource: DataSource?,
                isFirstResource: Boolean,
            ): Boolean {
                counter.incrementAndGet()
                return false
            }
        }

    private class SelfReferentialContextWrapper(base: Context) : ContextWrapper(base) {
        override fun getBaseContext(): Context = this
        override fun getApplicationContext(): Context? = null
    }

    private class LifecycleOwnerActivity(base: Context, delegate: LifecycleOwner) :
        Activity(), LifecycleOwner by delegate {
        init { attachBaseContext(base) }
    }

    private class TestAnimatableDrawable : Drawable(), Animatable {
        private var animating = false
        override fun draw(canvas: Canvas) {}
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(colorFilter: ColorFilter?) {}
        @Deprecated("Deprecated in Java") override fun getOpacity(): Int = PixelFormat.TRANSPARENT
        override fun start() { animating = true }
        override fun stop() { animating = false }
        override fun isRunning(): Boolean = animating
    }
}
