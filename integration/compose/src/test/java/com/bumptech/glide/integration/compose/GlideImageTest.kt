package com.bumptech.glide.integration.compose

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalGlideComposeApi::class)
@RunWith(AndroidJUnit4::class)
class GlideImageTest {

    @get:Rule(order = 1) val composeRule = createComposeRule()

    @Test
    fun glideImage_zeroWidthFillBounds_doesNotCrash() {
        composeRule.setContent {
            GlideImage(
                model = null,
                contentDescription = null,
                modifier = Modifier.width(0.dp).heightIn(0.dp, 100.dp),
                contentScale = ContentScale.FillBounds,
                loading = placeholder(android.R.drawable.star_on),
            )
        }
    }

    @Test
    fun glideImage_inIntrinsicWidthColumn_usesBoundedLayoutSize() {
        var requestedSize: Pair<Int, Int>? = null
        var expectedWidth = 0
        var expectedHeight = 0

        composeRule.setContent {
            val density = LocalDensity.current
            expectedWidth = with(density) { 200.dp.roundToPx() }
            expectedHeight = with(density) { 100.dp.roundToPx() }
            Column(modifier = Modifier.width(IntrinsicSize.Max)) {
                Box(modifier = Modifier.width(200.dp))
                GlideImage(
                    model = ColorDrawable(Color.RED),
                    contentDescription = null,
                    modifier = Modifier.fillMaxWidth().aspectRatio(2f),
                ) {
                    it.addListener(
                        object : RequestListener<Drawable> {
                            override fun onLoadFailed(
                                e: GlideException?,
                                model: Any?,
                                target: Target<Drawable>,
                                isFirstResource: Boolean,
                            ): Boolean = false

                            override fun onResourceReady(
                                resource: Drawable,
                                model: Any,
                                target: Target<Drawable>?,
                                dataSource: DataSource,
                                isFirstResource: Boolean,
                            ): Boolean {
                                target?.getSize { width, height -> requestedSize = width to height }
                                return false
                            }
                        }
                    )
                }
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) { requestedSize != null }
        assertNotNull(requestedSize)
        assertEquals(expectedWidth to expectedHeight, requestedSize)
    }

    @Test
    fun glideImage_inIntrinsicHeightRow_usesBoundedLayoutSize() {
        var requestedSize: Pair<Int, Int>? = null
        var expectedWidth = 0
        var expectedHeight = 0

        composeRule.setContent {
            val density = LocalDensity.current
            expectedWidth = with(density) { 240.dp.roundToPx() }
            expectedHeight = with(density) { 120.dp.roundToPx() }
            Row(modifier = Modifier.height(IntrinsicSize.Min)) {
                Box(modifier = Modifier.height(120.dp))
                GlideImage(
                    model = ColorDrawable(Color.RED),
                    contentDescription = null,
                    modifier = Modifier.fillMaxHeight().aspectRatio(2f),
                ) {
                    it.addListener(
                        object : RequestListener<Drawable> {
                            override fun onLoadFailed(
                                e: GlideException?,
                                model: Any?,
                                target: Target<Drawable>,
                                isFirstResource: Boolean,
                            ): Boolean = false

                            override fun onResourceReady(
                                resource: Drawable,
                                model: Any,
                                target: Target<Drawable>?,
                                dataSource: DataSource,
                                isFirstResource: Boolean,
                            ): Boolean {
                                target?.getSize { width, height -> requestedSize = width to height }
                                return false
                            }
                        }
                    )
                }
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) { requestedSize != null }
        assertNotNull(requestedSize)
        assertEquals(expectedWidth to expectedHeight, requestedSize)
    }
}
