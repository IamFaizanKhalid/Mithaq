package com.iamfaizankhalid.mithaq.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.iamfaizankhalid.mithaq.R

/** The Mithaq seal: interlocking geometry in gold on deep emerald. */
@Composable
fun BrandMark(size: Dp = 30.dp) {
    Box(
        Modifier
            .size(size)
            .background(Color(0xFF0B3729), RoundedCornerShape(size * 0.30f)),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(R.drawable.ic_mithaq_mark),
            contentDescription = "Mithaq",
            modifier = Modifier.fillMaxSize().padding(size * 0.10f),
        )
    }
}
