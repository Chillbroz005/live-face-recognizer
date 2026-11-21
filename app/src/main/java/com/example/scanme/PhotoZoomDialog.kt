package com.example.scanme

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.view.Window
import com.bumptech.glide.Glide
import com.example.scanme.databinding.DialogPhotoZoomBinding

class PhotoZoomDialog(
    context: Context,
    private val title: String,
    private val photoUriString: String
) : Dialog(context) {

    private lateinit var binding: DialogPhotoZoomBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        binding = DialogPhotoZoomBinding.inflate(layoutInflater)
        setContentView(binding.root)

        window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        window?.setBackgroundDrawable(ColorDrawable(Color.BLACK))

        binding.tvZoomTitle.text = title
        binding.btnCloseZoom.setOnClickListener {
            dismiss()
        }

        Glide.with(context)
            .load(Uri.parse(photoUriString))
            .into(binding.zoomImageView)
    }
}
