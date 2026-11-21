package com.example.scanme

data class PersonGroup(
    var personName: String,
    var primaryPhotoUri: String,
    var photoCount: Int,
    val entities: MutableList<ReferenceFaceEntity>,
    var isSelected: Boolean = false
)
