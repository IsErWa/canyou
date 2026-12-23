package android.graphics.drawable

import android.content.res.ColorStateList

/** 点按水波纹：content 负责底色，mask 传 null 时按 content 轮廓裁剪 */
class RippleDrawable(color: ColorStateList, content: Drawable?, mask: Drawable?) : Drawable()
