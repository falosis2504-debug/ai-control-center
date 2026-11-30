package dev.acc.api;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/** Serves the built Vue SPA (copied into classpath:/static) for client-side routes. */
@Controller
public class SpaController {
    @GetMapping({"/", "/overview/**", "/projects/**", "/tasks/**", "/agents/**", "/sessions/**", "/workspace/**",
            "/actions/**", "/observability/**", "/settings/**", "/login"})
    public String index() { return "forward:/index.html"; }
}
