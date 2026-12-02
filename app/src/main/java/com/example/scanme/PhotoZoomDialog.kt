package com.example.scanme

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.view.Window
import com.bumptech.glide.Glide
import com.bumptech.glide.request.target.DrawableImageViewTarget
import com.example.scanme.databinding.DialogPhotoZoomBinding

class PhotoZoomDialog(
    context: Context,
    private val title: String,
    private val photoUriString: String,
    private val originalUriString: String? = null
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
    }

    override fun onStart() {
        super.onStart()
        binding.tvZoomSubtitle.text = ""
        val glide = Glide.with(binding.zoomImageView)
        val thumbnail = photoUriString.takeIf { it.isNotBlank() }?.let(Uri::parse)
        val original = originalUriString?.takeIf { it.isNotBlank() }?.let(Uri::parse)
        val request = glide.load(original ?: thumbnail).dontTransform()
        if (original != null && thumbnail != null && original != thumbnail) {
            request.error(glide.load(thumbnail).dontTransform())
        }
        request.into(object : DrawableImageViewTarget(binding.zoomImageView) {
            override fun setResource(resource: Drawable?) {
                super.setResource(resource)
                binding.zoomImageView.resetZoom()
            }

            override fun onLoadFailed(errorDrawable: Drawable?) {
                super.onLoadFailed(errorDrawable)
                binding.tvZoomSubtitle.text = "Photo unavailable"
            }
        })
    }

    override fun onStop() {
        Glide.with(binding.zoomImageView).clear(binding.zoomImageView)
        super.onStop()
    }
}
