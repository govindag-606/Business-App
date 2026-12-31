package com.trading.app.controller

import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam

@Controller
class LoginController {

    @GetMapping("/login")
    String loginPage(@RequestParam(value = "error", required = false) String error,
                     @RequestParam(value = "logout", required = false) String logout,
                     @RequestParam(value = "disabled", required = false) String disabled,
                     org.springframework.ui.Model model) {
        if (disabled != null) model.addAttribute("loginError", "This account is deactivated. Please contact your administrator.")
        else if (error != null) model.addAttribute("loginError", "Invalid username or password.")
        if (logout != null) model.addAttribute("loginMessage", "You have been logged out.")
        return "login"
    }
}
