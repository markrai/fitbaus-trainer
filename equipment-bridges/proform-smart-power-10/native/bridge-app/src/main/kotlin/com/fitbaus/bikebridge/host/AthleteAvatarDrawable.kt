// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable

internal object AthleteAvatarDrawable {
    fun icon(context: Context, kind: AthleteAvatarIcon?, color: Int, sizeDp: Int): Drawable {
        val resource = when (kind) {
            null -> R.drawable.workout_user_round
            AthleteAvatarIcon.BIRD -> R.drawable.avatar_bird
            AthleteAvatarIcon.BONE -> R.drawable.avatar_bone
            AthleteAvatarIcon.CAT -> R.drawable.avatar_cat
            AthleteAvatarIcon.DOG -> R.drawable.avatar_dog
            AthleteAvatarIcon.DUCK -> R.drawable.avatar_duck
            AthleteAvatarIcon.EGG -> R.drawable.avatar_egg
            AthleteAvatarIcon.ORIGAMI -> R.drawable.avatar_origami
            AthleteAvatarIcon.PANDA -> R.drawable.avatar_panda
            AthleteAvatarIcon.PAW_PRINT -> R.drawable.avatar_paw_print
            AthleteAvatarIcon.RABBIT -> R.drawable.avatar_rabbit
            AthleteAvatarIcon.RAT -> R.drawable.avatar_rat
            AthleteAvatarIcon.SNAIL -> R.drawable.avatar_snail
            AthleteAvatarIcon.SQUIRREL -> R.drawable.avatar_squirrel
            AthleteAvatarIcon.TURTLE -> R.drawable.avatar_turtle
            AthleteAvatarIcon.WORM -> R.drawable.avatar_worm
        }
        return requireNotNull(context.getDrawable(resource)).mutate().apply {
            setTint(color)
            val size = BridgeUiStateMapper.dp(sizeDp, context.resources.displayMetrics.density)
            setBounds(0, 0, size, size)
        }
    }

    fun circle(context: Context, avatar: AthleteAvatar?, sizeDp: Int): Drawable {
        val color = avatar?.color ?: Color.LTGRAY
        val density = context.resources.displayMetrics.density
        val size = BridgeUiStateMapper.dp(sizeDp, density)
        val inset = BridgeUiStateMapper.dp(sizeDp / 5, density)
        val ring = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.rgb(26, 30, 36))
            setStroke(BridgeUiStateMapper.dp(2, density), color)
        }
        return LayerDrawable(arrayOf(ring, icon(context, avatar?.icon, color, sizeDp))).apply {
            setLayerInset(1, inset, inset, inset, inset)
            setBounds(0, 0, size, size)
        }
    }
}
