package com.trading.app.dto

import jakarta.validation.constraints.*

class UserForm {

    @NotBlank(message = "Username is required")
    @Size(min = 3, max = 64, message = "Username must be between 3 and 64 characters")
    @Pattern(regexp = '^[a-zA-Z0-9_.-]+$',
             message = 'Username may only contain letters, digits, and _ . -')
    String username

    @NotBlank(message = "Password is required")
    @Size(min = 6, max = 100, message = "Password must be at least 6 characters")
    String password

    @NotBlank(message = "Firm name is required")
    @Size(min = 2, max = 200, message = "Firm name must be between 2 and 200 characters")
    String firmName
}
