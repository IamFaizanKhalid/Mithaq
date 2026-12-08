package com.iamfaizankhalid.mithaq.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.iamfaizankhalid.mithaq.R

/** The Mithaq seal: interlocking geometry in gold on deep emerald. */
@Composable
fun BrandMark(size: Dp = 30.dp) {
    Image(
        painter = painterResource(R.drawable.ic_mithaq_brand),
        contentDescription = "Mithaq",
        contentScale = ContentScale.Fit,
        modifier = Modifier.size(size),
    )
}
