package com.ticketing.web;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * When the built React app is copied into src/main/resources/static (see run-local.bat), Spring Boot serves the whole site.
 * Deep links such as /events/123 must return index.html so the React router can take over.
 */
@Controller
public class SpaController {
    @GetMapping({"/events/{id}", "/login", "/tickets", "/organiser", "/admin"})
    public String spa() {
        return "forward:/index.html";
    }
}
