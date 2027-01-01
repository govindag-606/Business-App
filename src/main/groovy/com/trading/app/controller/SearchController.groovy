package com.trading.app.controller

import com.trading.app.service.SearchService
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam

@Controller
@RequestMapping("/search")
class SearchController {

    private static final Logger log = LoggerFactory.getLogger(SearchController.class)

    private final SearchService searchService

    SearchController(SearchService searchService) {
        this.searchService = searchService
    }

    @GetMapping
    String search(Model model, @RequestParam(name = "q", required = false) String q) {
        def results = []
        def query = q?.trim() ?: ""

        if (query.length() > 0) {
            try {
                results = searchService.search(query)
            } catch (Exception e) {
                log.error("Search failed for query '{}': {}", query, e.message)
                model.addAttribute("error", "Search failed. Please try again.")
            }
        }

        model.addAttribute("results", results)
        model.addAttribute("query", query)
        model.addAttribute("resultCount", results.size())
        return "search"
    }
}
