package com.example.pocketcloudappforsharing

import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.view.Window
import android.widget.ImageView
import android.widget.TextView

class QrDialog {
    companion object {
        fun show(context: Context, bitmap: Bitmap, payload: String) {
            val dialog = Dialog(context)
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
            dialog.setContentView(R.layout.dialog_qr)
            dialog.findViewById<ImageView>(R.id.imageQr).setImageBitmap(bitmap)
            dialog.findViewById<TextView>(R.id.textPayload).text = payload
            dialog.show()
        }
    }
}


