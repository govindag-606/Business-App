package com.trading.app.dto

import jakarta.validation.constraints.*
import java.math.BigDecimal

class AccountForm {

    @NotBlank(message = "Account holder name is required")
    @Size(min = 2, max = 255, message = "Account holder name must be between 2 and 255 characters")
    String accountHolderName

    @NotNull(message = "Account type is required")
    String type

    String category              // AccountCategory name; blank = derived from type

    @Size(max = 100, message = "Bank name cannot exceed 100 characters")
    String bankName

    @Size(max = 50, message = "Account number cannot exceed 50 characters")
    String accountNumber

    @Size(max = 20, message = "IFSC code cannot exceed 20 characters")
    @Pattern(regexp = "^[A-Z0-9]*\$", message = "IFSC code must contain only uppercase letters and digits")
    String ifscCode

    @Size(max = 100, message = "Bank branch cannot exceed 100 characters")
    String bankBranch

    @DecimalMin(value = "0", message = "Opening balance cannot be negative")
    @DecimalMax(value = "999999999999", message = "Opening balance cannot exceed 999,999,999,999")
    BigDecimal openingBalance = 0.0
}
