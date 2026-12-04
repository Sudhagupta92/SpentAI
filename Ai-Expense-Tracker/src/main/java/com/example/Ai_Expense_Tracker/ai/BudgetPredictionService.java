package com.example.Ai_Expense_Tracker.ai;

import com.example.Ai_Expense_Tracker.entity.Expense;
import com.example.Ai_Expense_Tracker.repository.ExpenseRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class BudgetPredictionService {

    private final GeminiClient geminiClient;
    private final ExpenseRepository expenseRepository;

    /**
     * Predicts next month's budget using the user's historical expense data.
     *
     * Strategy:
     * 1. Try Gemini AI for a richer, insight-driven prediction.
     * 2. If Gemini is unavailable (rate-limited, error, timeout), fall back to a
     *    local Weighted Moving Average calculation using the user's real data.
     * 3. If the user has fewer than 2 expenses, return a helpful guidance message.
     */
    public String predictNextMonthBudget(Long userId) {
        if (userId == null || userId <= 0) {
            log.warn("Budget prediction requested with invalid userId: {}", userId);
            return "Unable to identify user account. Please sign in again.";
        }

        try {
            LocalDate end = LocalDate.now();
            LocalDate start = end.minusMonths(3);
            List<Expense> recentExpenses = expenseRepository
                    .findByUserIdAndDateBetween(userId, start, end);

            log.info("Budget prediction for user {}: found {} expenses in range {} to {}",
                    userId, recentExpenses != null ? recentExpenses.size() : 0, start, end);

            List<Expense> expensesToAnalyze = recentExpenses;
            if (expensesToAnalyze == null || expensesToAnalyze.size() < 2) {
                // Fallback: inspect full user expense history in case valid expenses are outside the 3-month window
                List<Expense> allExpenses = expenseRepository.findByUserId(userId);
                log.info("Budget prediction for user {}: last 3 months had < 2 expenses; full history has {} expenses",
                        userId, allExpenses != null ? allExpenses.size() : 0);

                if (allExpenses == null || allExpenses.size() < 2) {
                    int count = (allExpenses != null) ? allExpenses.size() : 0;
                    return "You need at least 2 recorded expenses to generate a budget prediction. "
                            + "You currently have " + count + ". "
                            + "Please add more expenses from your dashboard and try again.";
                }
                expensesToAnalyze = allExpenses;
            }

            List<Expense> validExpenses = expensesToAnalyze.stream()
                    .filter(e -> e != null && e.getDate() != null && e.getAmount() != null && e.getAmount() > 0)
                    .collect(Collectors.toList());

            if (validExpenses.size() < 2) {
                log.info("Budget prediction for user {}: only {} valid expenses with positive amount and date",
                        userId, validExpenses.size());
                return "You need at least 2 valid expenses with amounts greater than 0 to generate a budget prediction. "
                        + "You currently have " + validExpenses.size() + ".";
            }

            Map<YearMonth, List<Expense>> byMonth = validExpenses.stream()
                    .collect(Collectors.groupingBy(
                            e -> YearMonth.from(e.getDate())
                    ));

            String nextMonth = YearMonth.now()
                    .plusMonths(1)
                    .format(DateTimeFormatter.ofPattern("MMMM yyyy"));

            // Step 1: Always compute exact category-wise Weighted Moving Average deterministically from DB records
            ForecastResult forecast = computeWeightedForecast(validExpenses, byMonth);
            if (forecast.categoryPredictions.isEmpty() || forecast.total <= 0) {
                return "You need at least 2 valid expenses with positive amounts to generate a budget prediction.";
            }

            // Step 2: Optionally enrich narrative insights via Gemini (with deterministic fallback)
            String insightsBlock = tryGeminiInsights(forecast, byMonth, nextMonth, userId);
            if (insightsBlock == null) {
                log.info("Using local budget insights fallback for user {}", userId);
                insightsBlock = computeLocalInsights(forecast.categoryPredictions, forecast.total);
            }

            return formatPredictionOutput(nextMonth, forecast, insightsBlock);

        } catch (Exception e) {
            log.error("Budget prediction failed for user {}: {}", userId, e.getMessage(), e);
            return "Could not generate budget prediction: " + e.getMessage();
        }
    }

    private static class ForecastResult {
        final Map<String, Double> categoryPredictions;
        final double total;

        ForecastResult(Map<String, Double> categoryPredictions, double total) {
            this.categoryPredictions = categoryPredictions;
            this.total = total;
        }
    }

    /**
     * Computes deterministic category-wise next-month allocations using normalized
     * Weighted Moving Average weights:
     * - 3+ months: 20% oldest, 30% middle, 50% most recent (last 3 months)
     * - 2 months:  35% older, 65% newer
     * - 1 month:   100% single available month
     */
    private ForecastResult computeWeightedForecast(List<Expense> expenses,
                                                   Map<YearMonth, List<Expense>> byMonth) {
        List<YearMonth> sortedMonths = byMonth.keySet().stream()
                .sorted()
                .collect(Collectors.toList());

        Set<String> allCategories = expenses.stream()
                .filter(e -> e.getCategory() != null && e.getCategory().getName() != null && !e.getCategory().getName().isBlank())
                .map(e -> e.getCategory().getName().trim())
                .collect(Collectors.toCollection(TreeSet::new));

        boolean hasUncategorized = expenses.stream()
                .anyMatch(e -> e.getCategory() == null || e.getCategory().getName() == null || e.getCategory().getName().isBlank());
        if (hasUncategorized) {
            allCategories.add("Uncategorized");
        }

        Map<YearMonth, Map<String, Double>> monthCategoryTotals = new LinkedHashMap<>();
        for (YearMonth month : sortedMonths) {
            Map<String, Double> catTotals = new LinkedHashMap<>();
            List<Expense> monthExpenses = byMonth.get(month);

            Map<String, Double> categorized = monthExpenses.stream()
                    .filter(e -> e.getCategory() != null && e.getCategory().getName() != null && !e.getCategory().getName().isBlank())
                    .collect(Collectors.groupingBy(
                            e -> e.getCategory().getName().trim(),
                            Collectors.summingDouble(Expense::getAmount)
                    ));
            catTotals.putAll(categorized);

            double uncatTotal = monthExpenses.stream()
                    .filter(e -> e.getCategory() == null || e.getCategory().getName() == null || e.getCategory().getName().isBlank())
                    .mapToDouble(Expense::getAmount)
                    .sum();
            if (uncatTotal > 0) {
                catTotals.put("Uncategorized", uncatTotal);
            }

            monthCategoryTotals.put(month, catTotals);
        }

        double[] weights;
        if (sortedMonths.size() >= 3) {
            sortedMonths = sortedMonths.subList(sortedMonths.size() - 3, sortedMonths.size());
            weights = new double[]{0.20, 0.30, 0.50};
        } else if (sortedMonths.size() == 2) {
            weights = new double[]{0.35, 0.65};
        } else {
            weights = new double[]{1.0};
        }

        Map<String, Double> predictions = new LinkedHashMap<>();
        for (String category : allCategories) {
            double weightedSum = 0.0;
            for (int i = 0; i < sortedMonths.size(); i++) {
                YearMonth month = sortedMonths.get(i);
                double amount = monthCategoryTotals.getOrDefault(month, Collections.emptyMap())
                        .getOrDefault(category, 0.0);
                weightedSum += amount * weights[i];
            }
            double rounded = round2(weightedSum);
            if (rounded > 0) {
                predictions.put(category, rounded);
            }
        }

        Map<String, Double> sortedPredictions = predictions.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .collect(Collectors.toMap(
                        Map.Entry::getKey,
                        Map.Entry::getValue,
                        (a, b) -> a,
                        LinkedHashMap::new
                ));

        double total = round2(sortedPredictions.values().stream().mapToDouble(Double::doubleValue).sum());
        return new ForecastResult(sortedPredictions, total);
    }

    /**
     * Asks Gemini only for qualitative Trend Analysis & Top Tip based on the already-computed
     * deterministic forecast, so numeric allocations never fluctuate on recalculation.
     */
    private String tryGeminiInsights(ForecastResult forecast,
                                     Map<YearMonth, List<Expense>> byMonth,
                                     String nextMonth, Long userId) {
        try {
            StringBuilder summary = new StringBuilder();
            summary.append("Computed Weighted Moving Average Budget Forecast for ").append(nextMonth).append(":\n");
            forecast.categoryPredictions.forEach((cat, amt) ->
                    summary.append("- ").append(cat).append(": Rs ").append(String.format("%.2f", amt)).append("\n"));
            summary.append("Total Predicted: Rs ").append(String.format("%.2f", forecast.total)).append("\n\n");

            summary.append("Monthly historical totals:\n");
            byMonth.entrySet().stream()
                    .sorted(Map.Entry.comparingByKey())
                    .forEach(entry -> {
                        double monthTotal = entry.getValue().stream().mapToDouble(Expense::getAmount).sum();
                        summary.append("- ").append(entry.getKey().format(DateTimeFormatter.ofPattern("MMMM yyyy")))
                                .append(": Rs ").append(String.format("%.2f", monthTotal)).append("\n");
                    });

            String prompt = summary.toString() +
                    "\nWrite exactly two short plain-text lines for AI Budget Insights:\n" +
                    "Trend Analysis: [One concise sentence identifying the top spending category and trend]\n" +
                    "Top Tip: [One actionable saving tip referencing a concrete Rs reduction target]\n" +
                    "No markdown, no bullets, no code blocks.";

            log.info("Requesting Gemini AI budget insights for user {}", userId);
            String response = geminiClient.askGemini(prompt);
            if (response == null || response.trim().isEmpty()) {
                return null;
            }

            String lower = response.toLowerCase();
            if (lower.contains("rate limit")
                    || lower.contains("resource_exhausted")
                    || lower.contains("unavailable")
                    || lower.contains("invalid api key")
                    || lower.contains("could not read ai response")
                    || lower.contains("could not generate content")) {
                log.warn("Gemini unavailable for budget insights (user {}): {}",
                        userId, response.substring(0, Math.min(120, response.length())));
                return null;
            }

            if (!lower.contains("trend analysis:") || !lower.contains("top tip:")) {
                log.warn("Gemini insights response for user {} did not match expected format, using local insights", userId);
                return null;
            }

            return "AI Budget Insights:\n" + response.trim();
        } catch (Exception e) {
            log.warn("Gemini budget insights attempt failed: {}, using local insights", e.getMessage());
            return null;
        }
    }

    private String computeLocalInsights(Map<String, Double> predictions, double total) {
        StringBuilder insights = new StringBuilder();
        insights.append("AI Budget Insights:\n");

        Optional<Map.Entry<String, Double>> topCategory = predictions.entrySet().stream()
                .max(Map.Entry.comparingByValue());

        if (topCategory.isPresent() && total > 0) {
            String topName = topCategory.get().getKey();
            double topAmount = topCategory.get().getValue();
            double percentage = (topAmount / total) * 100;
            insights.append("Trend Analysis: ").append(topName)
                    .append(" is your highest predicted category at Rs ")
                    .append(String.format("%.2f", topAmount))
                    .append(" (").append(String.format("%.0f", percentage)).append("% of total budget).\n");

            double savingSuggestion = round2(topAmount * 0.10);
            insights.append("Top Tip: Try reducing your ").append(topName)
                    .append(" spending by 10% to save approximately Rs ")
                    .append(String.format("%.2f", savingSuggestion))
                    .append(" next month.");
        }

        return insights.toString();
    }

    private String formatPredictionOutput(String nextMonth, ForecastResult forecast, String insightsBlock) {
        StringBuilder result = new StringBuilder();
        result.append("Budget Prediction for ").append(nextMonth).append(":\n");

        forecast.categoryPredictions.forEach((cat, amt) ->
                result.append("• ").append(cat)
                        .append(": Rs ").append(String.format("%.2f", amt))
                        .append("\n"));

        result.append("Total Predicted: Rs ").append(String.format("%.2f", forecast.total)).append("\n\n");
        result.append("---\n\n");
        result.append(insightsBlock);
        return result.toString();
    }

    private double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}