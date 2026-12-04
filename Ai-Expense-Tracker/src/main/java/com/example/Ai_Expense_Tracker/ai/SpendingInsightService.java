package com.example.Ai_Expense_Tracker.ai;

import com.example.Ai_Expense_Tracker.dto.InsightResponseDTO;
import com.example.Ai_Expense_Tracker.entity.Expense;
import com.example.Ai_Expense_Tracker.repository.ExpenseRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class SpendingInsightService {

    private final GeminiClient geminiClient;
    private final ExpenseRepository expenseRepository;

    public InsightResponseDTO getSpendingInsights(Long userId) {
        if (userId == null || userId <= 0) {
            log.warn("Spending insights requested with invalid userId: {}", userId);
            return new InsightResponseDTO(
                    "Unable to identify your user account. Please sign in again.",
                    0.0, 0L, 0.0
            );
        }

        try {
            LocalDate end = LocalDate.now();
            LocalDate start = end.minusDays(30);
            List<Expense> rawExpenses = expenseRepository
                    .findByUserIdAndDateBetween(userId, start, end);

            List<Expense> expenses = (rawExpenses == null ? Collections.<Expense>emptyList() : rawExpenses).stream()
                    .filter(e -> e != null && e.getAmount() != null && e.getAmount() > 0)
                    .collect(Collectors.toList());

            log.info("Spending insights for user {}: found {} valid expenses between {} and {}",
                    userId, expenses.size(), start, end);

            if (expenses.isEmpty()) {
                return new InsightResponseDTO(
                        "You haven't added any expenses in the last 30 days yet! Go ahead and log a few purchases on your dashboard, and I'll jump right in to help you look over your habits.",
                        0.0, 0L, 0.0
                );
            }

            double total = expenses.stream()
                    .mapToDouble(Expense::getAmount)
                    .sum();

            long totalTransactions = expenses.size();
            double dailyAverage = total / 30.0;

            // Group transactions by category entity name
            Map<String, List<Expense>> groupedByCategory = expenses.stream()
                    .filter(e -> e.getCategory() != null && e.getCategory().getName() != null && !e.getCategory().getName().isBlank())
                    .collect(Collectors.groupingBy(e -> e.getCategory().getName().trim()));

            List<Expense> uncategorizedExpenses = expenses.stream()
                    .filter(e -> e.getCategory() == null || e.getCategory().getName() == null || e.getCategory().getName().isBlank())
                    .collect(Collectors.toList());

            // Format data with deep transaction item context details
            StringBuilder rawDataFeed = new StringBuilder();
            rawDataFeed.append("Total money spent this month: Rs ").append(String.format("%.2f", total)).append("\n");
            rawDataFeed.append("Number of things bought: ").append(totalTransactions).append("\n");
            rawDataFeed.append("Average spending per day: Rs ").append(String.format("%.2f", dailyAverage)).append("\n");

            if (!groupedByCategory.isEmpty()) {
                rawDataFeed.append("\nDetailed breakdown by categories and items:\n");
                groupedByCategory.forEach((category, categoryExpenses) -> {
                    double categoryTotal = categoryExpenses.stream().mapToDouble(Expense::getAmount).sum();
                    double percentage = total > 0 ? (categoryTotal / total) * 100 : 0.0;

                    rawDataFeed.append("- ").append(category)
                            .append(": Total Rs ").append(String.format("%.2f", categoryTotal))
                            .append(" (").append(String.format("%.1f", percentage)).append("%)\n");

                    String itemDetails = categoryExpenses.stream()
                            .map(e -> String.format("'%s' costing Rs %.0f", safeDesc(e), e.getAmount()))
                            .distinct()
                            .limit(5)
                            .collect(Collectors.joining(", "));

                    rawDataFeed.append("  [Actual items logged here: ").append(itemDetails).append("]\n");
                });
            }

            if (!uncategorizedExpenses.isEmpty()) {
                double uncatTotal = uncategorizedExpenses.stream().mapToDouble(Expense::getAmount).sum();
                String uncatDetails = uncategorizedExpenses.stream()
                        .map(e -> String.format("'%s' costing Rs %.0f", safeDesc(e), e.getAmount()))
                        .distinct()
                        .limit(5)
                        .collect(Collectors.joining(", "));
                rawDataFeed.append("- Uncategorized items (").append(uncategorizedExpenses.size())
                        .append("): Total Rs ").append(String.format("%.2f", uncatTotal))
                        .append(" [Actual items: ").append(uncatDetails).append("]\n");
            }

            String prompt = rawDataFeed.toString() +
                    "\nTask: You are a friendly, encouraging personal finance companion talking directly to a real person. " +
                    "Look at their spending summary above along with the item names provided and give them exactly 5 short, separate thoughts.\n\n" +
                    "CRITICAL LANGUAGE RULES:\n" +
                    "1. Speak like a supportive, smart friend. Use warm terms like 'your monthly budget', 'shopping runs', 'groceries', or 'eating out'.\n" +
                    "2. NEVER use technical database or machine learning jargon. Absolutely ban terms like: 'telemetry', 'row density', 'metrics', 'matrix', 'outflow', 'unallocated elements', 'data profiles', or 'user rows'.\n" +
                    "3. ANTI-REPETITION MANDATE: Do NOT say things like 'your Other category went high' or 'explore your Other column'. Instead, read the actual text descriptions provided inside the square brackets for that category! Call out those real item names directly (e.g., 'Your annual gym registration' or 'Your high electricity bill' instead of saying 'Other').\n" +
                    "4. Structure your response exactly as 5 standalone sentences, each on a brand new line. Do not write any numbering (1.), bullet dashes (-), bold formatting (**), titles, or introductory greetings. Just plain, warm sentences.\n\n" +
                    "Line 1: An interesting, clear observation about where most of their money went this month by reading the actual item names inside the highest spending categories.\n" +
                    "Line 2: A second observation pointing out a specific item trend, luxury purchase, or a nice low spending category from their breakdown.\n" +
                    "Line 3: An observation about how often they spend or their uncategorized items if they exist.\n" +
                    "Line 4: A highly practical, simple tip to save cash next month based on their specific transaction descriptions with a concrete estimated saving value in Rs (e.g., 'Try skipping just a couple of takeaway coffees to save around Rs 400 next month!').\n" +
                    "Line 5: A short, high-energy sentence cheering them on for keeping track of their cash.";

            log.info("Requesting friendly human insight generation for user profile ID: {}", userId);
            String insights = geminiClient.askGemini(prompt);

            if (isGeminiUnavailableOrInvalid(insights)) {
                log.warn("Gemini unavailable or returned unusable insights for user {} (response: {}). Using local data-driven insights fallback.",
                        userId, insights != null ? insights.substring(0, Math.min(120, insights.length())) : "null");
                String fallbackInsights = computeLocalInsights(
                        expenses, groupedByCategory, uncategorizedExpenses, total, totalTransactions, dailyAverage);
                return new InsightResponseDTO(fallbackInsights, total, totalTransactions, dailyAverage);
            }

            log.info("Generated Gemini spending insights successfully for user {}", userId);
            return new InsightResponseDTO(insights.trim(), total, totalTransactions, dailyAverage);

        } catch (Exception e) {
            log.error("Error generating spending insights for user {}: {}", userId, e.getMessage(), e);
            return new InsightResponseDTO(
                    "We hit a tiny roadblock reading your wallet data. Give it another try in a moment!",
                    0.0, 0L, 0.0
            );
        }
    }

    private boolean isGeminiUnavailableOrInvalid(String insights) {
        if (insights == null || insights.trim().isEmpty()) {
            return true;
        }
        String lower = insights.toLowerCase();
        if (lower.contains("rate limit")
                || lower.contains("resource_exhausted")
                || lower.contains("unavailable")
                || lower.contains("invalid api key")
                || lower.contains("could not read ai response")
                || lower.contains("could not generate content")
                || lower.startsWith("error:")
                || lower.startsWith("error ")) {
            return true;
        }
        long validLines = Arrays.stream(insights.split("\\r?\\n"))
                .map(String::trim)
                .filter(line -> line.length() > 10)
                .count();
        return validLines < 2;
    }

    /**
     * Generates 5 personalized, data-driven insight lines from the user's real 30-day
     * expense records whenever Gemini is unavailable.
     */
    private String computeLocalInsights(List<Expense> expenses,
                                        Map<String, List<Expense>> groupedByCategory,
                                        List<Expense> uncategorizedExpenses,
                                        double total,
                                        long totalTransactions,
                                        double dailyAverage) {

        // Combine categorized groups and uncategorized items into unified ranking
        Map<String, List<Expense>> allGroups = new LinkedHashMap<>(groupedByCategory);
        if (!uncategorizedExpenses.isEmpty()) {
            allGroups.put("Uncategorized", uncategorizedExpenses);
        }

        List<Map.Entry<String, Double>> sortedCategories = allGroups.entrySet().stream()
                .map(entry -> Map.entry(
                        entry.getKey(),
                        entry.getValue().stream().mapToDouble(Expense::getAmount).sum()))
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .collect(Collectors.toList());

        List<String> lines = new ArrayList<>();

        // Line 1: Highest spending category & its top real purchase
        if (!sortedCategories.isEmpty()) {
            Map.Entry<String, Double> top = sortedCategories.get(0);
            String topCat = top.getKey();
            double topAmt = top.getValue();
            double pct = total > 0 ? (topAmt / total) * 100 : 0.0;

            Expense topItem = allGroups.get(topCat).stream()
                    .max(Comparator.comparingDouble(Expense::getAmount))
                    .orElse(null);

            if (topItem != null) {
                lines.add(String.format(
                        "Most of your spending went toward %s at Rs %.2f (%.1f%% of your monthly total), led by '%s' at Rs %.2f.",
                        topCat, topAmt, pct, safeDesc(topItem), topItem.getAmount()));
            } else {
                lines.add(String.format(
                        "Most of your spending went toward %s at Rs %.2f (%.1f%% of your monthly total).",
                        topCat, topAmt, pct));
            }
        }

        // Line 2: Second / lowest spending category or secondary purchase observation
        if (sortedCategories.size() >= 2) {
            Map.Entry<String, Double> second = sortedCategories.get(sortedCategories.size() - 1);
            String secCat = second.getKey();
            double secAmt = second.getValue();
            double secPct = total > 0 ? (secAmt / total) * 100 : 0.0;
            Expense secItem = allGroups.get(secCat).stream()
                    .max(Comparator.comparingDouble(Expense::getAmount))
                    .orElse(null);

            if (secItem != null) {
                lines.add(String.format(
                        "Your %s spending stayed lower at Rs %.2f (%.1f%%), including '%s' costing Rs %.2f.",
                        secCat, secAmt, secPct, safeDesc(secItem), secItem.getAmount()));
            } else {
                lines.add(String.format(
                        "Your %s spending stayed lower at Rs %.2f (%.1f%% of your total).",
                        secCat, secAmt, secPct));
            }
        } else {
            Expense biggest = expenses.stream().max(Comparator.comparingDouble(Expense::getAmount)).orElse(null);
            if (biggest != null) {
                lines.add(String.format(
                        "Your largest single purchase was '%s' for Rs %.2f on %s.",
                        safeDesc(biggest), biggest.getAmount(), biggest.getDate()));
            }
        }

        // Line 3: Spending frequency & uncategorized note
        if (!uncategorizedExpenses.isEmpty()) {
            lines.add(String.format(
                    "You logged %d purchase%s over the last 30 days averaging Rs %.2f per day, with %d item%s still uncategorized.",
                    totalTransactions, totalTransactions == 1 ? "" : "s",
                    dailyAverage,
                    uncategorizedExpenses.size(), uncategorizedExpenses.size() == 1 ? "" : "s"));
        } else {
            lines.add(String.format(
                    "Across %d categorized purchase%s in the last 30 days, your daily spending averaged Rs %.2f.",
                    totalTransactions, totalTransactions == 1 ? "" : "s", dailyAverage));
        }

        // Line 4: Actionable savings tip in Rs based on real top category/item
        if (!sortedCategories.isEmpty()) {
            String topCat = sortedCategories.get(0).getKey();
            double topAmt = sortedCategories.get(0).getValue();
            double suggestedSaving = Math.max(10.0, Math.round(topAmt * 0.10));
            Expense topItem = allGroups.get(topCat).stream()
                    .max(Comparator.comparingDouble(Expense::getAmount))
                    .orElse(null);

            if (topItem != null) {
                lines.add(String.format(
                        "Try trimming 10%% off your %s purchases like '%s' next month to save around Rs %.0f!",
                        topCat, safeDesc(topItem), suggestedSaving));
            } else {
                lines.add(String.format(
                        "Try trimming 10%% off your %s spending next month to save around Rs %.0f!",
                        topCat, suggestedSaving));
            }
        }

        // Line 5: Encouraging closing thought
        lines.add(String.format(
                "Great job tracking all Rs %.2f of your spending—every logged purchase brings you closer to smarter monthly budget control!",
                total));

        return String.join("\n", lines);
    }

    private String safeDesc(Expense e) {
        return (e.getDescription() != null && !e.getDescription().isBlank())
                ? e.getDescription().trim()
                : "Expense";
    }
}