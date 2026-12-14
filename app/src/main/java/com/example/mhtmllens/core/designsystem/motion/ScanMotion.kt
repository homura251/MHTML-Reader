package com.example.mhtmllens.core.designsystem.motion

import android.animation.ValueAnimator

internal object ScanMotion {
    val animate: Boolean get() = ValueAnimator.areAnimatorsEnabled()
}
