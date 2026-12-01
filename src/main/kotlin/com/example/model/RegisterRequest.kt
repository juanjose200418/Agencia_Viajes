package com.example.model

data class RegisterRequest(
    val firstname: String? = null,
    val lastname: String? = null,
    val email: String? = null,
    val pass: String? = null,
    val phone: String? = null,
    val address: String? = null,
)
