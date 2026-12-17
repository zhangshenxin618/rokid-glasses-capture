package org.aixr.rokid.phone

import android.graphics.Bitmap
import android.graphics.Matrix

object FrameOrientation {
    /** Caller owns the result; recycle input only when a new bitmap was returned. */
    fun rotate(input:Bitmap,degrees:Int):Bitmap {
        require(degrees in listOf(0,90,180,270))
        if(degrees==0)return input
        return Bitmap.createBitmap(input,0,0,input.width,input.height,Matrix().apply{postRotate(degrees.toFloat())},true)
    }
}
