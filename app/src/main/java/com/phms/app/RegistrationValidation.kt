package com.phms.app

internal fun registrationUserIdError(userID: String): String? = when {
    userID.isBlank() -> "User ID is required"
    userID.length < 8 -> "User ID must contain at least 8 characters"
    !userID.all { it.isLetterOrDigit() } -> "User ID must contain only letters and numbers"
    else -> null
}

internal fun registrationPasswordError(password: String): String? = when {
    password.isBlank() -> "Password is required"
    !password.any { it.isLetter() } -> "Password must contain a letter"
    !password.any { it.isDigit() } -> "Password must contain a number"
    !password.any { it.isUpperCase() } -> "Password must contain an uppercase letter"
    !password.any { !it.isLetterOrDigit() && !it.isWhitespace() } ->
        "Password must contain a special character"
    else -> null
}
