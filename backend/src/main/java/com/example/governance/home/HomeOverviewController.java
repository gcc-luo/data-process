package com.example.governance.home;

import java.security.Principal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HomeOverviewController {
    private final HomeOverviewService service;

    public HomeOverviewController(HomeOverviewService service) {
        this.service = service;
    }

    @GetMapping("/api/home/overview")
    public HomeOverviewService.OverviewResponse overview(
            @RequestParam(name = "days", defaultValue = "7") int days,
            Principal principal) {
        int normalizedDays = days == 30 ? 30 : 7;
        return service.overview(principal.getName(), normalizedDays);
    }
}
