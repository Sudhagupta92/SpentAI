package com.example.Ai_Expense_Tracker.ai;

import com.example.Ai_Expense_Tracker.entity.Expense;
import com.example.Ai_Expense_Tracker.repository.ExpenseRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.Month;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
@Slf4j
public class NaturalLanguageQueryService {

    private static final Pattern MONTH_YEAR_PATTERN = Pattern.compile(
            "\\b(january|jan|february|feb|march|mar|april|apr|may|june|jun|july|jul|august|aug|september|sept|sep|october|oct|november|nov|december|dec)(?:\\s*,?\\s*(\\d{4}))?\\b",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern TRUNCATED_YEAR_PATTERN = Pattern.compile(
            "(?i)\\b(?:january|jan|february|feb|march|mar|april|apr|may|june|jun|july|jul|august|aug|september|sept|sep|october|oct|november|nov|december|dec)\\s+\\d{1,3}$");

    private static final Map<String, Month> MONTH_ALIASES = Map.ofEntries(
            Map.entry("january", Month.JANUARY), Map.entry("jan", Month.JANUARY),
            Map.entry("february", Month.FEBRUARY), Map.entry("feb", Month.FEBRUARY),
            Map.entry("march", Month.MARCH), Map.entry("mar", Month.MARCH),
            Map.entry("april", Month.APRIL), Map.entry("apr", Month.APRIL),
            Map.entry("may", Month.MAY),
            Map.entry("june", Month.JUNE), Map.entry("jun", Month.JUNE),
            Map.entry("july", Month.JULY), Map.entry("jul", Month.JULY),
            Map.entry("august", Month.AUGUST), Map.entry("aug", Month.AUGUST),
            Map.entry("september", Month.SEPTEMBER), Map.entry("sept", Month.SEPTEMBER), Map.entry("sep", Month.SEPTEMBER),
            Map.entry("october", Month.OCTOBER), Map.entry("oct", Month.OCTOBER),
            Map.entry("november", Month.NOVEMBER), Map.entry("nov", Month.NOVEMBER),
            Map.entry("december", Month.DECEMBER), Map.entry("dec", Month.DECEMBER)
    );

    private final GeminiClient geminiClient;
    private final ExpenseRepository expenseRepository;
    private final Clock clock;

    @Autowired
    public NaturalLanguageQueryService(GeminiClient geminiClient, ExpenseRepository expenseRepository) {
        this(geminiClient, expenseRepository, Clock.systemDefaultZone());
    }

    NaturalLanguageQueryService(GeminiClient geminiClient, ExpenseRepository expenseRepository, Clock clock) {
        this.geminiClient = geminiClient;
        this.expenseRepository = expenseRepository;
        this.clock = clock;
    }

    /**
     * Answers natural language questions about user expenses.
     * Strategy:
     * 1. Retrieve the user's real transactions from PostgreSQL using the actual current date.
     * 2. Pre-compute accurate date-window totals (last 7 days, last 30 days, this month, last 90 days)
     *    and category-wise totals so Gemini never invents or miscalculates numbers.
     * 3. Attempt to get a conversational explanation from Gemini AI grounded in the computed data.
     * 4. If Gemini is unavailable or contradicts computed counts, return a deterministic database answer.
     */
    public String answerQuery(Long userId, String userQuestion) {
        if (userId == null || userId <= 0) {
            log.warn("NL query requested with invalid userId: {}", userId);
            return "Unable to identify your user account. Please sign in again.";
        }

        try {
            LocalDate today = LocalDate.now(clock);
            List<YearMonth> requestedMonths = parseRequestedMonths(userQuestion, today);

            // Multi-month comparison (e.g., "Compare my spending in November 2026 and December 2026")
            if (requestedMonths.size() >= 2) {
                return handleMonthComparisonQuery(userId, requestedMonths, today, userQuestion);
            }

            // If a single specific month/year is requested, query strictly within [monthStart, monthEnd]
            if (requestedMonths.size() == 1) {
                YearMonth requestedMonth = requestedMonths.get(0);
                LocalDate monthStart = requestedMonth.atDay(1);
                LocalDate monthEnd = requestedMonth.atEndOfMonth();
                List<Expense> monthExpenses = filterValidExpenses(
                        expenseRepository.findByUserIdAndDateBetween(userId, monthStart, monthEnd));

                String monthLabel = formatMonthLabel(requestedMonth);
                log.info("NL monthly query for user {} ({} to {}): found {} transactions",
                        userId, monthStart, monthEnd, monthExpenses.size());

                if (monthExpenses.isEmpty()) {
                    return String.format("You have no recorded expenses in %s (%s to %s) (Total: **Rs 0.00** across 0 transactions).",
                            monthLabel, monthStart, monthEnd);
                }

                String geminiMonthAnswer = tryGeminiScopedMonthQuery(userId, monthExpenses, monthLabel, monthStart, monthEnd, today, userQuestion);
                if (geminiMonthAnswer != null && !geminiMonthAnswer.isBlank()) {
                    return geminiMonthAnswer;
                }

                log.info("Using deterministic monthly fallback for user {} ({})", userId, monthLabel);
                return computeFallbackAnswer(monthExpenses, userQuestion, today);
            }

            LocalDate last90Start = today.minusDays(90);
            LocalDate last30Start = today.minusDays(30);

            List<Expense> rawRecent90 = expenseRepository
                    .findByUserIdAndDateBetween(userId, last90Start, today);

            List<Expense> recent90 = filterValidExpenses(rawRecent90);
            boolean usingFullHistory = false;

            // If no expenses in last 90 days, check all user expenses
            List<Expense> contextExpenses = recent90;
            if (contextExpenses.isEmpty()) {
                contextExpenses = filterValidExpenses(expenseRepository.findByUserId(userId));
                usingFullHistory = !contextExpenses.isEmpty();
            }

            if (contextExpenses.isEmpty()) {
                return "You haven't recorded any expenses yet. Once you add transactions on your dashboard, "
                        + "I can analyze your spending by category, track your largest purchases, and answer any budget questions!";
            }

            List<Expense> last30Expenses = filterByDateRange(contextExpenses, last30Start, today);

            log.info("NL query for user {} on {}: {} expenses in last 90 days ({} in last 30 days, fullHistoryFallback={})",
                    userId, today, recent90.size(), last30Expenses.size(), usingFullHistory);

            // Attempt Gemini AI first with explicit current date & pre-computed summaries
            String geminiAnswer = tryGeminiQuery(userId, contextExpenses, today, usingFullHistory, userQuestion);
            if (geminiAnswer != null && !geminiAnswer.isBlank()) {
                return geminiAnswer;
            }

            // Fallback: Compute exact answer from database transactions
            log.info("Generating database-driven fallback response for user {} question: '{}'", userId, userQuestion);
            return computeFallbackAnswer(contextExpenses, userQuestion, today);

        } catch (Exception e) {
            log.error("Natural language query failed for user {}: {}", userId, e.getMessage(), e);
            return "Could not process your question right now. Please try again in a moment.";
        }
    }

    YearMonth parseRequestedMonth(String question, LocalDate today) {
        List<YearMonth> months = parseRequestedMonths(question, today);
        return months.isEmpty() ? null : months.get(0);
    }

    List<YearMonth> parseRequestedMonths(String question, LocalDate today) {
        if (question == null || question.isBlank()) {
            return Collections.emptyList();
        }
        Matcher matcher = MONTH_YEAR_PATTERN.matcher(question);
        List<Month> rawMonths = new ArrayList<>();
        List<Integer> rawYears = new ArrayList<>();

        while (matcher.find()) {
            Month month = MONTH_ALIASES.get(matcher.group(1).toLowerCase(Locale.ROOT));
            if (month != null) {
                rawMonths.add(month);
                String yearStr = matcher.group(2);
                rawYears.add(yearStr != null ? Integer.parseInt(yearStr) : null);
            }
        }
        if (rawMonths.isEmpty()) {
            return Collections.emptyList();
        }

        // Inherit trailing explicit year for phrases like "November and December 2026"
        YearMonth[] resolved = new YearMonth[rawMonths.size()];
        Integer inheritedYear = null;
        for (int i = rawMonths.size() - 1; i >= 0; i--) {
            Month month = rawMonths.get(i);
            Integer explicitYear = rawYears.get(i);
            if (explicitYear != null) {
                inheritedYear = explicitYear;
                resolved[i] = YearMonth.of(explicitYear, month);
            } else if (inheritedYear != null) {
                resolved[i] = YearMonth.of(inheritedYear, month);
            } else {
                YearMonth candidate = YearMonth.of(today.getYear(), month);
                if (candidate.isAfter(YearMonth.from(today))) {
                    candidate = YearMonth.of(today.getYear() - 1, month);
                }
                resolved[i] = candidate;
            }
        }

        return new ArrayList<>(new LinkedHashSet<>(Arrays.asList(resolved)));
    }

    private String formatMonthLabel(YearMonth month) {
        return month.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.US));
    }

    private record MonthSlice(YearMonth yearMonth, String label, LocalDate start, LocalDate end,
                              List<Expense> expenses, double total) {
    }

    private record ComparisonContext(List<MonthSlice> slices, String categoryLabel,
                                     double difference, String percentageSummary) {
    }

    private String handleMonthComparisonQuery(Long userId, List<YearMonth> requestedMonths,
                                              LocalDate today, String userQuestion) {
        Map<YearMonth, List<Expense>> queriedByMonth = new LinkedHashMap<>();
        for (YearMonth month : requestedMonths) {
            LocalDate start = month.atDay(1);
            LocalDate end = month.atEndOfMonth();
            List<Expense> monthExpenses = filterValidExpenses(
                    expenseRepository.findByUserIdAndDateBetween(userId, start, end));
            queriedByMonth.put(month, monthExpenses);
            log.info("NL comparison query month slice for user {} ({} to {}): found {} transactions",
                    userId, start, end, monthExpenses.size());
        }

        ComparisonContext context = buildComparisonContext(queriedByMonth, userQuestion);
        boolean allEmpty = context.slices().stream().allMatch(s -> s.expenses().isEmpty());
        if (allEmpty) {
            return formatComparisonFallback(context);
        }

        String geminiComparison = tryGeminiMonthComparisonQuery(userId, context, today, userQuestion);
        if (geminiComparison != null && !geminiComparison.isBlank()) {
            return geminiComparison;
        }

        log.info("Using deterministic month comparison fallback for user {} ({})",
                userId, requestedMonths);
        return formatComparisonFallback(context);
    }

    private ComparisonContext buildComparisonContext(Map<YearMonth, List<Expense>> expensesByMonth,
                                                     String userQuestion) {
        List<Expense> combined = expensesByMonth.values().stream()
                .flatMap(List::stream)
                .collect(Collectors.toList());

        String lowerQuery = (userQuestion != null) ? userQuestion.toLowerCase(Locale.ROOT).trim() : "";
        CategoryResolution catResolution = resolveTargetCategory(lowerQuery, combined);
        String targetCategory = catResolution.hasTarget() ? catResolution.effectiveLabel() : null;

        List<MonthSlice> slices = new ArrayList<>();
        for (Map.Entry<YearMonth, List<Expense>> entry : expensesByMonth.entrySet()) {
            YearMonth ym = entry.getKey();
            List<Expense> rawMonth = entry.getValue();
            List<Expense> scoped = rawMonth;
            if (targetCategory != null) {
                String matchedName = catResolution.matchedCategory();
                String aliasLabel = catResolution.requestedLabel();
                scoped = rawMonth.stream()
                        .filter(e -> {
                            String c = categoryName(e);
                            return (matchedName != null && c.equalsIgnoreCase(matchedName))
                                    || (aliasLabel != null && c.equalsIgnoreCase(aliasLabel));
                        })
                        .collect(Collectors.toList());
            }
            double total = scoped.stream().mapToDouble(Expense::getAmount).sum();
            slices.add(new MonthSlice(ym, formatMonthLabel(ym), ym.atDay(1), ym.atEndOfMonth(), scoped, total));
        }

        MonthSlice first = slices.get(0);
        MonthSlice second = slices.get(1);
        double difference = Math.abs(second.total() - first.total());

        // Compare chronologically (earlier -> later) for unambiguous percentage change phrasing
        MonthSlice earlier = first.yearMonth().isAfter(second.yearMonth()) ? second : first;
        MonthSlice later = (earlier == first) ? second : first;

        String pctSummary;
        if (Math.abs(later.total() - earlier.total()) < 0.005) {
            pctSummary = String.format(Locale.US, "Spending in %s and %s was equal (**Rs %.2f**, 0.00%% change).",
                    earlier.label(), later.label(), earlier.total());
        } else if (earlier.total() == 0.0) {
            pctSummary = String.format(Locale.US,
                    "%s had **Rs %.2f** in spending while %s had **Rs 0.00** (no baseline spending in %s for percentage change).",
                    later.label(), later.total(), earlier.label(), earlier.label());
        } else {
            double pctChange = ((later.total() - earlier.total()) / earlier.total()) * 100.0;
            String direction = pctChange >= 0 ? "higher" : "lower";
            pctSummary = String.format(Locale.US, "%s spending was **%.2f%% %s** than %s.",
                    later.label(), Math.abs(pctChange), direction, earlier.label());
        }

        return new ComparisonContext(slices, targetCategory, difference, pctSummary);
    }

    private String formatComparisonFallback(ComparisonContext context) {
        StringBuilder sb = new StringBuilder();
        String categorySuffix = (context.categoryLabel() != null)
                ? " on **" + context.categoryLabel() + "**"
                : "";

        if (context.slices().stream().allMatch(s -> s.expenses().isEmpty())) {
            String monthNames = context.slices().stream()
                    .map(MonthSlice::label)
                    .collect(Collectors.joining(" or "));
            if (context.categoryLabel() != null) {
                return String.format(Locale.US,
                        "You spent **Rs 0.00** on **%s** in %s (0 matching transactions).",
                        context.categoryLabel(), monthNames);
            }
            return String.format(Locale.US,
                    "You have no recorded expenses in %s (**Rs 0.00** across 0 transactions in each month).",
                    monthNames);
        }

        sb.append("Monthly Spending Comparison").append(categorySuffix).append(":\n");
        for (MonthSlice slice : context.slices()) {
            String topCategories = "";
            if (!slice.expenses().isEmpty() && context.categoryLabel() == null) {
                Map<String, Double> byCat = slice.expenses().stream()
                        .collect(Collectors.groupingBy(
                                this::categoryName,
                                Collectors.summingDouble(Expense::getAmount)));
                topCategories = " (" + byCat.entrySet().stream()
                        .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                        .map(e -> String.format(Locale.US, "%s: Rs %.2f", e.getKey(), e.getValue()))
                        .collect(Collectors.joining(", ")) + ")";
            }
            sb.append(String.format(Locale.US,
                    "- **%s**: **Rs %.2f** across %d transaction(s)%s\n",
                    slice.label(), slice.total(), slice.expenses().size(), topCategories));
        }

        sb.append(String.format(Locale.US, "- **Difference**: **Rs %.2f**\n", context.difference()));
        sb.append(context.percentageSummary());
        return sb.toString();
    }

    private String tryGeminiMonthComparisonQuery(Long userId, ComparisonContext context,
                                                 LocalDate today, String userQuestion) {
        try {
            StringBuilder promptData = new StringBuilder();
            promptData.append("Current Date: ").append(today).append("\n");
            if (context.categoryLabel() != null) {
                promptData.append("Requested Category Filter: ").append(context.categoryLabel()).append("\n");
            }
            promptData.append("\nPre-Computed Monthly Comparison Summary (from PostgreSQL):\n");

            for (MonthSlice slice : context.slices()) {
                appendWindowSummary(promptData, slice.label() + " (" + slice.start() + " to " + slice.end() + ")", slice.expenses());
                if (slice.expenses().isEmpty()) {
                    promptData.append("  -> Recorded spending for ").append(slice.label())
                            .append(": Rs 0.00 across 0 transactions\n");
                }
            }
            promptData.append(String.format(Locale.US, "Pre-Computed Difference: Rs %.2f\n", context.difference()));
            promptData.append("Pre-Computed Change: ").append(context.percentageSummary().replace("**", "")).append("\n");

            promptData.append("\nFiltered Transactions Across Compared Months:\n");
            promptData.append("Date | Description | Amount (Rs) | Category\n");
            promptData.append("-----|-------------|-------------|--------\n");

            context.slices().stream()
                    .flatMap(s -> s.expenses().stream())
                    .sorted(Comparator.comparing(Expense::getDate))
                    .limit(100)
                    .forEach(e -> promptData.append(e.getDate()).append(" | ")
                            .append(e.getDescription()).append(" | ")
                            .append("Rs ").append(String.format(Locale.US, "%.2f", e.getAmount())).append(" | ")
                            .append(categoryName(e)).append("\n"));

            String prompt = promptData +
                    "\nUser's question: " + userQuestion +
                    "\n\nInstructions:\n" +
                    "- Compare ALL requested months using ONLY the pre-computed summaries and transactions above\n" +
                    "- State the exact total (**Rs X.XX**) and transaction count for EVERY requested month\n" +
                    "- Include the exact difference (**Rs " + String.format(Locale.US, "%.2f", context.difference()) + "**) and percentage comparison\n" +
                    "- Do NOT claim a month's data is missing or unavailable when its summary/transactions are provided above\n" +
                    "- Write a complete, concise 2-4 sentence response ending with a period.\n" +
                    "Answer:";

            log.info("Requesting Gemini comparison answer for user {}: '{}'", userId, userQuestion);
            String answer = geminiClient.askGemini(prompt);

            if (isUnusableGeminiResponse(answer)) {
                return null;
            }

            String trimmed = answer.trim();
            if (isIncompleteOrTruncated(trimmed) || !isValidComparisonResponse(trimmed, context)) {
                log.warn("Gemini comparison response failed validation ('{}'); using deterministic fallback.", trimmed);
                return null;
            }

            return trimmed;
        } catch (Exception e) {
            log.warn("Gemini comparison query failed: {}. Falling back to deterministic calculation.", e.getMessage());
            return null;
        }
    }

    private boolean isValidComparisonResponse(String answer, ComparisonContext context) {
        String lower = answer.toLowerCase(Locale.ROOT);
        if (lower.contains("not available") || lower.contains("no data")
                || lower.contains("data is missing") || lower.contains("unavailable")) {
            return false;
        }

        // Every compared month must be referenced and match its computed total
        for (MonthSlice slice : context.slices()) {
            String fullMonth = slice.yearMonth().getMonth().name().toLowerCase(Locale.ROOT);
            String abbrevMonth = fullMonth.substring(0, 3);
            if (!lower.contains(fullMonth) && !lower.contains(abbrevMonth)) {
                return false;
            }
            String expectedTotal = String.format(Locale.US, "%.2f", slice.total());
            String expectedIntTotal = String.format(Locale.US, "%.0f", slice.total());
            if (!answer.contains(expectedTotal) && !(slice.total() == Math.rint(slice.total()) && answer.contains(expectedIntTotal))) {
                return false;
            }
        }

        String expectedDiff = String.format(Locale.US, "%.2f", context.difference());
        String expectedIntDiff = String.format(Locale.US, "%.0f", context.difference());
        return answer.contains(expectedDiff)
                || (context.difference() == Math.rint(context.difference()) && answer.contains(expectedIntDiff));
    }

    private String tryGeminiScopedMonthQuery(Long userId, List<Expense> monthExpenses, String monthLabel,
                                             LocalDate monthStart, LocalDate monthEnd, LocalDate today, String userQuestion) {
        try {
            StringBuilder expenseData = new StringBuilder();
            expenseData.append("Current Date: ").append(today).append("\n");
            expenseData.append("Requested Month Scope: ").append(monthLabel)
                    .append(" (").append(monthStart).append(" to ").append(monthEnd).append(")\n\n");
            expenseData.append("Pre-Computed Accurate Summary for ").append(monthLabel).append(" (from PostgreSQL):\n");
            appendWindowSummary(expenseData, monthLabel + " (" + monthStart + " to " + monthEnd + ")", monthExpenses);

            expenseData.append("\nFiltered Transactions for ").append(monthLabel).append(" ONLY:\n");
            expenseData.append("Date | Description | Amount (Rs) | Category\n");
            expenseData.append("-----|-------------|-------------|--------\n");

            monthExpenses.stream()
                    .sorted(Comparator.comparing(Expense::getDate))
                    .limit(100)
                    .forEach(e -> expenseData.append(e.getDate()).append(" | ")
                            .append(e.getDescription()).append(" | ")
                            .append("Rs ").append(String.format("%.2f", e.getAmount())).append(" | ")
                            .append(categoryName(e)).append("\n"));

            String prompt = expenseData.toString() +
                    "\nUser's question: " + userQuestion +
                    "\n\nInstructions:\n" +
                    "- Answer STRICTLY for " + monthLabel + " using ONLY the filtered data and pre-computed summary above\n" +
                    "- Do NOT invent or include amounts from any other month\n" +
                    "- Use the exact Rs amounts (format as **Rs X.XX**) and transaction count provided\n" +
                    "- If the user asks about a category that has 0 transactions in " + monthLabel + ", state clearly that **Rs 0.00** (0 transactions) was spent on that category in " + monthLabel + "\n" +
                    "- Write a complete, concise 1-3 sentence response ending with a period.\n" +
                    "Answer:";

            log.info("Requesting Gemini monthly answer for user {} ({}): '{}'", userId, monthLabel, userQuestion);
            String answer = geminiClient.askGemini(prompt);

            if (isUnusableGeminiResponse(answer)) {
                return null;
            }

            String trimmed = answer.trim();
            if (isIncompleteOrTruncated(trimmed)) {
                log.warn("Gemini monthly response appears truncated/incomplete ('{}'); using deterministic fallback.", trimmed);
                return null;
            }

            return trimmed;
        } catch (Exception e) {
            log.warn("Gemini monthly query failed: {}. Falling back to deterministic calculation.", e.getMessage());
            return null;
        }
    }

    private List<Expense> filterValidExpenses(List<Expense> raw) {
        if (raw == null) {
            return Collections.emptyList();
        }
        return raw.stream()
                .filter(e -> e != null && e.getDate() != null && e.getAmount() != null)
                .collect(Collectors.toList());
    }

    private List<Expense> filterByDateRange(List<Expense> expenses, LocalDate start, LocalDate end) {
        return expenses.stream()
                .filter(e -> !e.getDate().isBefore(start) && !e.getDate().isAfter(end))
                .collect(Collectors.toList());
    }

    private String tryGeminiQuery(Long userId, List<Expense> expenses, LocalDate today,
                                  boolean usingFullHistory, String userQuestion) {
        try {
            LocalDate last30Start = today.minusDays(30);
            LocalDate last7Start = today.minusDays(7);
            LocalDate monthStart = today.withDayOfMonth(1);
            LocalDate last90Start = today.minusDays(90);

            List<Expense> last30 = filterByDateRange(expenses, last30Start, today);
            List<Expense> last7 = filterByDateRange(expenses, last7Start, today);
            List<Expense> thisMonth = filterByDateRange(expenses, monthStart, today);

            StringBuilder expenseData = new StringBuilder();
            expenseData.append("Current Date: ").append(today).append("\n\n");
            expenseData.append("Pre-Computed Accurate Spending Summaries (from PostgreSQL):\n");
            appendWindowSummary(expenseData, "Last 30 Days (" + last30Start + " to " + today + ")", last30);
            appendWindowSummary(expenseData, "Last 7 Days (" + last7Start + " to " + today + ")", last7);
            appendWindowSummary(expenseData, "This Month (" + monthStart + " to " + today + ")", thisMonth);
            String broaderLabel = usingFullHistory
                    ? "All Recorded History"
                    : "Last 90 Days (" + last90Start + " to " + today + ")";
            appendWindowSummary(expenseData, broaderLabel, expenses);

            expenseData.append("\nIndividual Expense Transactions:\n");
            expenseData.append("Date | Description | Amount (Rs) | Category\n");
            expenseData.append("-----|-------------|-------------|--------\n");

            List<Expense> sorted = expenses.stream()
                    .sorted(Comparator.comparing(Expense::getDate))
                    .collect(Collectors.toList());

            if (sorted.size() > 100) {
                sorted = sorted.subList(sorted.size() - 100, sorted.size());
            }

            for (Expense e : sorted) {
                expenseData.append(e.getDate()).append(" | ")
                        .append(e.getDescription()).append(" | ")
                        .append("Rs ").append(String.format("%.2f", e.getAmount())).append(" | ")
                        .append(categoryName(e))
                        .append("\n");
            }

            String prompt = expenseData.toString() +
                    "\nUser's question: " + userQuestion +
                    "\n\nInstructions:\n" +
                    "- Use the Current Date and Pre-Computed Accurate Spending Summaries above as the single source of truth\n" +
                    "- Do NOT recalculate, alter, or invent totals; use the exact Rs amounts and category totals given above\n" +
                    "- Be specific with amounts in Rs (use **Rs X.XX** for amounts)\n" +
                    "- Keep answer concise, accurate, and helpful (max 3-4 lines)\n" +
                    "- If the relevant date window has 0 transactions, clearly state that Rs 0.00 was spent in that window\n" +
                    "Answer:";

            log.info("Requesting Gemini answer for user {}: '{}'", userId, userQuestion);
            String answer = geminiClient.askGemini(prompt);

            if (isUnusableGeminiResponse(answer)) {
                log.warn("Gemini query unavailable or rate-limited: '{}'. Falling back to local data engine.", answer);
                return null;
            }

            String trimmed = answer.trim();
            if (isIncompleteOrTruncated(trimmed)) {
                log.warn("Gemini response appears truncated/incomplete ('{}'); using deterministic fallback.", trimmed);
                return null;
            }

            String lowerAnswer = trimmed.toLowerCase();
            String lowerQ = userQuestion != null ? userQuestion.toLowerCase() : "";

            // Guard against LLM falsely claiming "no expenses in the last 30 days" when transactions exist
            if (!last30.isEmpty() && lowerQ.contains("30 day")
                    && (lowerAnswer.contains("no expenses") || lowerAnswer.contains("no transactions") || lowerAnswer.contains("0 transactions"))) {
                log.warn("Gemini falsely claimed no transactions in last 30 days despite {} records; using deterministic fallback.", last30.size());
                return null;
            }

            return trimmed;

        } catch (Exception e) {
            log.warn("Gemini query attempt failed: {}. Falling back to database calculations.", e.getMessage());
            return null;
        }
    }

    private boolean isUnusableGeminiResponse(String answer) {
        if (answer == null || answer.isBlank()) {
            return true;
        }
        String lower = answer.toLowerCase();
        return lower.contains("ai service unavailable")
                || lower.contains("rate limit")
                || lower.contains("resource_exhausted")
                || lower.contains("could not read ai response")
                || lower.contains("could not generate content")
                || lower.contains("ai response truncated");
    }

    boolean isIncompleteOrTruncated(String text) {
        if (text == null || text.isBlank()) {
            return true;
        }
        String trimmed = text.trim();
        if (trimmed.length() < 8) {
            return true;
        }
        // Unclosed markdown bold marker "**"
        int boldCount = 0;
        int idx = 0;
        while ((idx = trimmed.indexOf("**", idx)) != -1) {
            boldCount++;
            idx += 2;
        }
        if (boldCount % 2 != 0) {
            return true;
        }
        // Cut off mid-year like "November 202"
        if (TRUNCATED_YEAR_PATTERN.matcher(trimmed).find()) {
            return true;
        }
        // Ends with dangling punctuation or connector words
        if (trimmed.endsWith(",") || trimmed.endsWith(":") || trimmed.endsWith(";")
                || trimmed.endsWith("-") || trimmed.endsWith("(")) {
            return true;
        }
        String lower = trimmed.toLowerCase();
        return lower.endsWith(" in") || lower.endsWith(" of") || lower.endsWith(" on")
                || lower.endsWith(" at") || lower.endsWith(" for") || lower.endsWith(" to")
                || lower.endsWith(" was") || lower.endsWith(" is") || lower.endsWith(" across")
                || lower.endsWith(" rs") || lower.endsWith(" rs.");
    }

    private void appendWindowSummary(StringBuilder sb, String label, List<Expense> windowExpenses) {
        double total = windowExpenses.stream().mapToDouble(Expense::getAmount).sum();
        sb.append("- ").append(label).append(": Total **Rs ").append(String.format("%.2f", total))
                .append("** across ").append(windowExpenses.size()).append(" transaction(s)\n");

        if (!windowExpenses.isEmpty()) {
            Map<String, Double> catTotals = windowExpenses.stream()
                    .collect(Collectors.groupingBy(
                            this::categoryName,
                            Collectors.summingDouble(Expense::getAmount)
                    ));
            String breakdown = catTotals.entrySet().stream()
                    .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                    .map(e -> String.format("%s: Rs %.2f", e.getKey(), e.getValue()))
                    .collect(Collectors.joining(", "));
            sb.append("  Categories: ").append(breakdown).append("\n");
        }
    }

    private String categoryName(Expense e) {
        return (e.getCategory() != null && e.getCategory().getName() != null && !e.getCategory().getName().isBlank())
                ? e.getCategory().getName().trim()
                : "Uncategorized";
    }

    public String computeFallbackAnswer(List<Expense> expenses, String question) {
        return computeFallbackAnswer(expenses, question, LocalDate.now(clock));
    }

    /**
     * Deterministically calculates accurate answers from real transaction records
     * (including date-window filtering) when external AI service is unavailable.
     */
    public String computeFallbackAnswer(List<Expense> allExpenses, String question, LocalDate today) {
        String q = (question != null) ? question.toLowerCase().trim() : "";

        // Apply date-window filtering if the question specifies multiple months, a single month/year, or a relative time range
        List<Expense> expenses = filterValidExpenses(allExpenses);
        String periodDesc = null;

        List<YearMonth> requestedMonths = parseRequestedMonths(question, today);
        if (requestedMonths.size() >= 2) {
            Map<YearMonth, List<Expense>> expensesByMonth = new LinkedHashMap<>();
            for (YearMonth month : requestedMonths) {
                expensesByMonth.put(month, filterByDateRange(expenses, month.atDay(1), month.atEndOfMonth()));
            }
            return formatComparisonFallback(buildComparisonContext(expensesByMonth, question));
        }

        YearMonth requestedMonth = requestedMonths.isEmpty() ? null : requestedMonths.get(0);
        if (requestedMonth != null) {
            LocalDate start = requestedMonth.atDay(1);
            LocalDate end = requestedMonth.atEndOfMonth();
            expenses = filterByDateRange(expenses, start, end);
            String monthLabel = formatMonthLabel(requestedMonth);
            periodDesc = "in " + monthLabel + " (" + start + " to " + end + ")";
        } else if (q.contains("30 day") || q.contains("last month") || q.contains("past month")) {
            LocalDate start = today.minusDays(30);
            expenses = filterByDateRange(expenses, start, today);
            periodDesc = "in the last 30 days (" + start + " to " + today + ")";
        } else if (q.contains("7 day") || q.contains("last week") || q.contains("past week")) {
            LocalDate start = today.minusDays(7);
            expenses = filterByDateRange(expenses, start, today);
            periodDesc = "in the last 7 days (" + start + " to " + today + ")";
        } else if (q.contains("this month") || q.contains("current month")) {
            LocalDate start = today.withDayOfMonth(1);
            expenses = filterByDateRange(expenses, start, today);
            periodDesc = "this month (" + start + " to " + today + ")";
        } else if (q.contains("today")) {
            expenses = filterByDateRange(expenses, today, today);
            periodDesc = "today (" + today + ")";
        }

        if (expenses.isEmpty()) {
            if (periodDesc != null) {
                return String.format("You have no recorded expenses %s (Total: **Rs 0.00** across 0 transactions).", periodDesc);
            }
            return "You have no recorded expenses in this period (Total: **Rs 0.00** across 0 transactions).";
        }

        double totalSpent = expenses.stream().mapToDouble(Expense::getAmount).sum();
        int totalCount = expenses.size();

        boolean asksCount = q.contains("number of transactions") || q.contains("how many transactions")
                || q.contains("how many purchases") || q.contains("how many expenses")
                || q.contains("transaction count");
        boolean asksTotal = q.contains("how much did i spend") || q.contains("total")
                || q.contains("overall") || q.contains("how much have i spent")
                || q.contains("spending in") || q.contains("spent in");
        boolean asksTopCategory = q.contains("highest spending") || q.contains("which category")
                || q.contains("top category") || q.contains("where do i spend the most")
                || q.contains("most spent category");

        // Transaction count query (e.g., "Number of transactions in November 2026")
        if (asksCount && !asksTopCategory) {
            String scope = (periodDesc != null) ? " " + periodDesc : "";
            return String.format("You recorded **%d transaction%s**%s, with total spending of **Rs %.2f**.",
                    totalCount, totalCount == 1 ? "" : "s", scope, totalSpent);
        }

        // Combined total + highest spending category query
        if ((asksTotal || periodDesc != null) && asksTopCategory) {
            Map<String, Double> categoryTotals = expenses.stream()
                    .collect(Collectors.groupingBy(
                            this::categoryName,
                            Collectors.summingDouble(Expense::getAmount)
                    ));
            Optional<Map.Entry<String, Double>> top = categoryTotals.entrySet().stream()
                    .max(Map.Entry.comparingByValue());
            String scope = (periodDesc != null) ? periodDesc : "across your recorded transactions";
            if (top.isPresent()) {
                double pct = totalSpent > 0 ? (top.get().getValue() / totalSpent) * 100 : 0;
                long catCount = expenses.stream()
                        .filter(e -> categoryName(e).equalsIgnoreCase(top.get().getKey()))
                        .count();
                return String.format("You spent a total of **Rs %.2f** across %d transaction(s) %s. Your highest spending category is **%s** at **Rs %.2f** (%.1f%% across %d transaction%s).",
                        totalSpent, totalCount, scope, top.get().getKey(), top.get().getValue(), pct, catCount, catCount == 1 ? "" : "s");
            }
        }

        // 1. Biggest / Highest / Maximum expense
        if (q.contains("biggest") || q.contains("highest expense") || q.contains("maximum")
                || q.contains("most expensive") || q.contains("largest expense") || q.contains("top expense")) {
            Expense max = expenses.stream().max(Comparator.comparingDouble(Expense::getAmount)).orElse(null);
            if (max != null) {
                return String.format("Your biggest single expense was **%s** for **Rs %.2f** on %s (Category: %s).",
                        max.getDescription(), max.getAmount(), max.getDate(), categoryName(max));
            }
        }

        // 2. Smallest / Lowest / Minimum expense
        if (q.contains("smallest") || q.contains("lowest expense") || q.contains("cheapest") || q.contains("minimum expense")) {
            Expense min = expenses.stream().min(Comparator.comparingDouble(Expense::getAmount)).orElse(null);
            if (min != null) {
                return String.format("Your smallest recorded expense was **%s** for **Rs %.2f** on %s (Category: %s).",
                        min.getDescription(), min.getAmount(), min.getDate(), categoryName(min));
            }
        }

        // 3. Highest spending category / top category
        if (asksTopCategory) {
            Map<String, Double> categoryTotals = expenses.stream()
                    .collect(Collectors.groupingBy(
                            this::categoryName,
                            Collectors.summingDouble(Expense::getAmount)
                    ));

            Optional<Map.Entry<String, Double>> top = categoryTotals.entrySet().stream()
                    .max(Map.Entry.comparingByValue());

            if (top.isPresent()) {
                double pct = totalSpent > 0 ? (top.get().getValue() / totalSpent) * 100 : 0;
                long count = expenses.stream()
                        .filter(e -> categoryName(e).equalsIgnoreCase(top.get().getKey()))
                        .count();

                return String.format("Your highest spending category is **%s** at **Rs %.2f** (%.1f%% of your total spending across %d transaction%s).",
                        top.get().getKey(), top.get().getValue(), pct, count, count == 1 ? "" : "s");
            }
        }

        // 4. Daily average / average spending
        if (q.contains("average") || q.contains("daily spending") || q.contains("avg")) {
            double avgPerTransaction = totalSpent / Math.max(1, totalCount);

            LocalDate minDate = expenses.stream().map(Expense::getDate).min(LocalDate::compareTo).orElse(today);
            LocalDate maxDate = expenses.stream().map(Expense::getDate).max(LocalDate::compareTo).orElse(today);
            long days = Math.max(1, ChronoUnit.DAYS.between(minDate, maxDate) + 1);
            double dailyAvg = totalSpent / days;

            return String.format("Your average expense per transaction is **Rs %.2f** across %d transaction(s). Over this %d-day period, your estimated daily average spending is **Rs %.2f**.",
                    avgPerTransaction, totalCount, days, dailyAvg);
        }

        // 5. Category or Keyword specific spending
        Map<String, List<Expense>> byCategory = expenses.stream()
                .collect(Collectors.groupingBy(this::categoryName));

        CategoryResolution catResolution = resolveTargetCategory(q, expenses);
        String matchedCategory = catResolution.matchedCategory();
        String requestedCategoryLabel = catResolution.requestedLabel();

        if (matchedCategory != null && byCategory.containsKey(matchedCategory)) {
            List<Expense> catExpenses = byCategory.get(matchedCategory);
            double catTotal = catExpenses.stream().mapToDouble(Expense::getAmount).sum();
            double pct = totalSpent > 0 ? (catTotal / totalSpent) * 100 : 0;

            String sampleItems = catExpenses.stream()
                    .map(e -> String.format("%s (Rs %.0f)", e.getDescription(), e.getAmount()))
                    .limit(3)
                    .collect(Collectors.joining(", "));

            String scope = (periodDesc != null) ? " " + periodDesc : "";
            return String.format("You spent a total of **Rs %.2f** on **%s**%s across %d transaction(s) (%.1f%% of spending).\nRecent purchases: %s.",
                    catTotal, matchedCategory, scope, catExpenses.size(), pct, sampleItems);
        }

        if (requestedCategoryLabel != null) {
            String scope = (periodDesc != null) ? " " + periodDesc : "";
            return String.format("You spent **Rs 0.00** on **%s**%s (0 matching transactions).",
                    requestedCategoryLabel, scope);
        }

        // 6. Total spending / date-scoped total
        if (asksTotal || periodDesc != null) {
            String scope = (periodDesc != null) ? " " + periodDesc : "";
            return String.format("You have spent a total of **Rs %.2f** across %d recorded transaction(s)%s.",
                    totalSpent, totalCount, scope);
        }

        // 7. Latest / recent expense
        if (q.contains("latest") || q.contains("recent") || q.contains("last expense") || q.contains("last purchase")) {
            Expense latest = expenses.stream().max(Comparator.comparing(Expense::getDate)).orElse(null);
            if (latest != null) {
                return String.format("Your most recent recorded expense was **%s** for **Rs %.2f** on %s (Category: %s).",
                        latest.getDescription(), latest.getAmount(), latest.getDate(), categoryName(latest));
            }
        }

        // 8. Search by description keyword matching
        List<Expense> descMatches = expenses.stream()
                .filter(e -> containsWord(e.getDescription(), q))
                .collect(Collectors.toList());

        if (!descMatches.isEmpty()) {
            double matchTotal = descMatches.stream().mapToDouble(Expense::getAmount).sum();
            String sample = descMatches.stream()
                    .map(e -> String.format("%s: Rs %.2f", e.getDescription(), e.getAmount()))
                    .limit(3)
                    .collect(Collectors.joining(", "));
            return String.format("Found %d transaction(s) matching your inquiry totaling **Rs %.2f**:\n• %s",
                    descMatches.size(), matchTotal, sample);
        }

        // 9. General overview fallback with real data
        Map<String, Double> categoryTotals = expenses.stream()
                .collect(Collectors.groupingBy(
                        this::categoryName,
                        Collectors.summingDouble(Expense::getAmount)
                ));

        String topCat = categoryTotals.entrySet().stream()
                .max(Map.Entry.comparingByValue())
                .map(e -> String.format("%s (Rs %.2f)", e.getKey(), e.getValue()))
                .orElse("N/A");

        Expense biggest = expenses.stream().max(Comparator.comparingDouble(Expense::getAmount)).orElse(null);
        String biggestStr = (biggest != null) ? String.format("%s (Rs %.2f)", biggest.getDescription(), biggest.getAmount()) : "N/A";

        return String.format("Here is a quick summary of your spending records:\n"
                        + "• **Total Spending:** Rs %.2f across %d transactions\n"
                        + "• **Top Category:** %s\n"
                        + "• **Biggest Expense:** %s\n\n"
                        + "You can ask for specific category spending (e.g. food, travel), your largest expense, or average daily spending!",
                totalSpent, totalCount, topCat, biggestStr);
    }

    private record CategoryResolution(String matchedCategory, String requestedLabel) {
        boolean hasTarget() {
            return matchedCategory != null || requestedLabel != null;
        }

        String effectiveLabel() {
            return matchedCategory != null ? matchedCategory : requestedLabel;
        }
    }

    private CategoryResolution resolveTargetCategory(String lowerQuery, Collection<Expense> scopeExpenses) {
        if (lowerQuery == null || lowerQuery.isBlank()) {
            return new CategoryResolution(null, null);
        }
        Set<String> categories = scopeExpenses.stream()
                .map(this::categoryName)
                .collect(Collectors.toCollection(LinkedHashSet::new));

        for (String catName : categories) {
            if (lowerQuery.contains(catName.toLowerCase(Locale.ROOT))) {
                return new CategoryResolution(catName, catName);
            }
        }

        if (lowerQuery.contains("food") || lowerQuery.contains("eat") || lowerQuery.contains("dining") || lowerQuery.contains("restaurant")
                || lowerQuery.contains("meal") || lowerQuery.contains("snack") || lowerQuery.contains("lunch") || lowerQuery.contains("dinner") || lowerQuery.contains("swiggy") || lowerQuery.contains("zomato")) {
            return new CategoryResolution(findCategoryFuzzy(categories, "Food", "Dining", "Groceries"), "Food");
        }
        if (lowerQuery.contains("transport") || lowerQuery.contains("commute") || lowerQuery.contains("travel") || lowerQuery.contains("uber")
                || lowerQuery.contains("cab") || lowerQuery.contains("ola") || lowerQuery.contains("fuel") || lowerQuery.contains("petrol")) {
            String label = lowerQuery.contains("travel") ? "Travel" : "Transportation";
            return new CategoryResolution(findCategoryFuzzy(categories, "Transportation", "Travel", "Fuel", "Commute"), label);
        }
        if (lowerQuery.contains("grocery") || lowerQuery.contains("groceries") || lowerQuery.contains("supermarket") || lowerQuery.contains("mart")) {
            return new CategoryResolution(findCategoryFuzzy(categories, "Groceries", "Food", "Household"), "Groceries");
        }
        if (lowerQuery.contains("bill") || lowerQuery.contains("electricity") || lowerQuery.contains("utility") || lowerQuery.contains("utilities") || lowerQuery.contains("recharge") || lowerQuery.contains("wifi")) {
            return new CategoryResolution(findCategoryFuzzy(categories, "Bills", "Utilities"), "Utilities");
        }
        if (lowerQuery.contains("shopping") || lowerQuery.contains("cloth") || lowerQuery.contains("amazon") || lowerQuery.contains("myntra")) {
            return new CategoryResolution(findCategoryFuzzy(categories, "Shopping", "Entertainment"), "Shopping");
        }
        if (lowerQuery.contains("entertainment") || lowerQuery.contains("movie") || lowerQuery.contains("netflix")) {
            return new CategoryResolution(findCategoryFuzzy(categories, "Entertainment"), "Entertainment");
        }
        if (lowerQuery.contains("healthcare") || lowerQuery.contains("medical") || lowerQuery.contains("doctor") || lowerQuery.contains("pharmacy")) {
            return new CategoryResolution(findCategoryFuzzy(categories, "Healthcare"), "Healthcare");
        }
        if (lowerQuery.contains("education") || lowerQuery.contains("course") || lowerQuery.contains("book") || lowerQuery.contains("tuition")) {
            return new CategoryResolution(findCategoryFuzzy(categories, "Education"), "Education");
        }
        return new CategoryResolution(null, null);
    }

    private String findCategoryFuzzy(Set<String> categories, String... preferences) {
        for (String pref : preferences) {
            for (String c : categories) {
                if (c.equalsIgnoreCase(pref) || c.toLowerCase().contains(pref.toLowerCase()) || pref.toLowerCase().contains(c.toLowerCase())) {
                    return c;
                }
            }
        }
        return null;
    }

    private boolean containsWord(String description, String query) {
        if (description == null || query == null) return false;
        String descLower = description.toLowerCase();
        String[] words = query.split("\\s+");
        for (String word : words) {
            if (word.length() > 3 && descLower.contains(word)) {
                return true;
            }
        }
        return false;
    }
}