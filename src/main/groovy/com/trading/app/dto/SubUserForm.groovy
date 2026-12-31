package com.trading.app.dto

import jakarta.validation.constraints.*

class SubUserForm {
    @NotBlank(message = "Username is required")
    @Size(min = 3, max = 64)
    @Pattern(regexp = '^[a-zA-Z0-9_.-]+$',
             message = 'Username may only contain letters, digits, and _ . -')
    String username

    @Size(min = 6, max = 100, message = "Password must be between 6 and 100 characters")
    String password          // required on create, blank on edit (keep existing)

    @NotBlank(message = "Role is required")
    String role              // FIRM_EDITOR | FIRM_VIEWER (FIRM_ADMIN not allowed via this form)

    List<String> capabilities = []
}
