package com.example.shared.exception

class AiSearchUnavailableException(
    val reasonCode: String,
    cause: Throwable? = null,
) : RuntimeException("La búsqueda con IA no está disponible temporalmente. Inténtalo de nuevo en unos instantes.", cause)
