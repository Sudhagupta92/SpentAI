package com.example.Ai_Expense_Tracker.controller;

import com.example.Ai_Expense_Tracker.ai.*;
import com.example.Ai_Expense_Tracker.dto.InsightResponseDTO;
import com.example.Ai_Expense_Tracker.entity.Category;
import com.example.Ai_Expense_Tracker.entity.User;
import com.example.Ai_Expense_Tracker.repository.UserRepository;
import com.example.Ai_Expense_Tracker.security.SecurityUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.*;

import java.util.Map;


@RestController
@RequestMapping("/api/ai")
@RequiredArgsConstructor
@Slf4j
public class AIController {

    private final GeminiClient geminiClient;
    private final CategorySuggestionService categorySuggestionService;
    private final SpendingInsightService spendingInsightService;
    private final NaturalLanguageQueryService nlQueryService;
    private final BudgetPredictionService budgetPredictionService;
    private final UserRepository userRepository;
    @GetMapping("/test")
    public ResponseEntity<String> testGemini(@RequestParam String prompt) {
        if (!SecurityUtil.hasRole("ROLE_ADMIN")) {
            throw new AccessDeniedException("Access denied");
        }
        log.info("AI test endpoint called with prompt length: {}", prompt != null ? prompt.length() : 0);
        String response = geminiClient.askGemini(prompt);
        return ResponseEntity.ok(response);
    }

    // Suggest Category
    @PostMapping("/suggest-category")
    public ResponseEntity<String> suggestCategory(@RequestBody Map<String, String> body) {
        String description = body.get("description");
        if (description == null || description.trim().isEmpty()) {
            return ResponseEntity.badRequest().body("Description is required");
        }
        String username = SecurityUtil.currentUsername();
        User currentUser = (username != null)
                ? userRepository.findByUsername(username).orElse(null)
                : null;
        log.info("Suggesting category for user: {}", currentUser != null ? currentUser.getId() : "anonymous");
        Category suggested = categorySuggestionService.suggestCategory(description.trim(), currentUser);
        if (suggested != null) {
            return ResponseEntity.ok("Suggested Category: " + suggested.getName());
        }
        return ResponseEntity.ok("AI unavailable - please try again in 1 minute");
    }
    //  Get Spending Insights (will be used later)
    // GET http://localhost:8080/api/ai/insights?userId=1
    @GetMapping("/insights")
    public ResponseEntity<?> getInsights(@RequestParam(required = false) Long userId) {
        if (userId == null || userId <= 0) {
            log.warn("Spending insights called without valid userId: {}", userId);
            return ResponseEntity.badRequest().body(Map.of("message", "User ID is required to generate spending insights."));
        }
        requireOwnerOrAdmin(userId);
        log.info("Getting spending insights for user: {}", userId);
        InsightResponseDTO insights = spendingInsightService.getSpendingInsights(userId);
        return ResponseEntity.ok(insights);
    }

    // Natural Language Query
    // Body: { "question": "How much did I spend on food last week?" }
    @PostMapping("/query")
    public ResponseEntity<String> queryExpenses(
            @RequestParam(required = false) Long userId,
            @RequestBody Map<String, String> body) {

        if (userId == null || userId <= 0) {
            log.warn("NL query called without valid userId: {}", userId);
            return ResponseEntity.badRequest().body("User ID is required");
        }
        requireOwnerOrAdmin(userId);
        String question = body.get("question");
        if (question == null || question.trim().isEmpty()) {
            return ResponseEntity.badRequest().body("Question is required");
        }
        log.info("Processing NL query for user {}: {}", userId, question.trim());
        try {
            String answer = nlQueryService.answerQuery(userId, question.trim());
            return ResponseEntity.ok(answer);
        } catch (Exception e) {
            log.error("Error processing query for user {}: {}", userId, e.getMessage(), e);
            return ResponseEntity.ok("I could not process that question right now. Please try asking again in a moment.");
        }
    }

    //  Budget Prediction
    @GetMapping("/predict")
    public ResponseEntity<String> predictBudget(@RequestParam(required = false) Long userId) {
        if (userId == null || userId <= 0) {
            log.warn("Budget prediction called without valid userId: {}", userId);
            return ResponseEntity.badRequest().body("User ID is required to generate a budget prediction.");
        }
        requireOwnerOrAdmin(userId);
        log.info("Predicting budget for user: {}", userId);
        try {
            String prediction = budgetPredictionService.predictNextMonthBudget(userId);
            return ResponseEntity.ok(prediction);
        } catch (Exception e) {
            log.error("Unhandled error predicting budget for user {}: {}", userId, e.getMessage(), e);
            return ResponseEntity.internalServerError()
                    .body("Could not generate budget prediction right now. Please try again later.");
        }
    }

    private void requireOwnerOrAdmin(Long userId) {
        if (SecurityUtil.hasRole("ROLE_ADMIN")) {
            return;
        }
        String username = SecurityUtil.currentUsername();
        if (username == null) {
            throw new AccessDeniedException("Not authenticated");
        }
        User current = userRepository.findByUsername(username)
                .orElseThrow(() -> new AccessDeniedException("User not found"));
        if (!current.getId().equals(userId)) {
            throw new AccessDeniedException("Access denied");
        }
    }
}