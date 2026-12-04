package com.example.Ai_Expense_Tracker.ai;

import com.example.Ai_Expense_Tracker.entity.Category;
import com.example.Ai_Expense_Tracker.entity.Expense;
import com.example.Ai_Expense_Tracker.repository.ExpenseRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NaturalLanguageQueryServiceTest {

    private static final Clock FIXED_CLOCK =
            Clock.fixed(LocalDate.of(2026, 12, 4).atStartOfDay(ZoneOffset.UTC).toInstant(), ZoneOffset.UTC);

    @Mock
    private GeminiClient geminiClient;

    @Mock
    private ExpenseRepository expenseRepository;

    private NaturalLanguageQueryService createService() {
        return new NaturalLanguageQueryService(geminiClient, expenseRepository, FIXED_CLOCK);
    }

    private Expense makeExpense(String desc, double amount, LocalDate date, String categoryName) {
        Expense e = new Expense();
        e.setDescription(desc);
        e.setAmount(amount);
        e.setDate(date);
        if (categoryName != null) {
            e.setCategory(new Category(categoryName));
        }
        return e;
    }

    @Test
    void passesCurrentDateAndPrecomputedLast30DaysTotalsToGemini() {
        NaturalLanguageQueryService service = createService();
        List<Expense> expenses = List.of(
                makeExpense("Grocery", 500.0, LocalDate.of(2026, 12, 4), "Food"),
                makeExpense("Bus fare", 300.0, LocalDate.of(2026, 11, 12), "Travel"),
                makeExpense("Dinner", 200.0, LocalDate.of(2026, 12, 4), "Food")
        );

        when(expenseRepository.findByUserIdAndDateBetween(
                eq(2L), eq(LocalDate.of(2026, 9, 5)), eq(LocalDate.of(2026, 12, 4))))
                .thenReturn(expenses);
        when(geminiClient.askGemini(anyString()))
                .thenReturn("In the last 30 days, you spent **Rs 1000.00**, with **Food** as your highest category at **Rs 700.00**.");

        String result = service.answerQuery(2L,
                "How much did I spend in the last 30 days, and which category has the highest spending?");

        ArgumentCaptor<String> promptCaptor = ArgumentCaptor.forClass(String.class);
        verify(geminiClient).askGemini(promptCaptor.capture());
        String prompt = promptCaptor.getValue();

        assertTrue(prompt.contains("Current Date: 2026-12-04"), prompt);
        assertTrue(prompt.contains("Last 30 Days (2026-11-04 to 2026-12-04): Total **Rs 1000.00** across 3 transaction(s)"), prompt);
        assertTrue(prompt.contains("Food: Rs 700.00, Travel: Rs 300.00"), prompt);
        assertTrue(result.contains("Rs 1000.00"));
        assertTrue(result.contains("Rs 700.00"));
    }

    @Test
    void overridesGeminiWhenItFalselyClaimsNoExpensesInLast30Days() {
        NaturalLanguageQueryService service = createService();
        List<Expense> expenses = List.of(
                makeExpense("Grocery", 500.0, LocalDate.of(2026, 12, 4), "Food"),
                makeExpense("Bus fare", 300.0, LocalDate.of(2026, 11, 12), "Travel"),
                makeExpense("Dinner", 200.0, LocalDate.of(2026, 12, 4), "Food")
        );

        when(expenseRepository.findByUserIdAndDateBetween(eq(2L), any(), any()))
                .thenReturn(expenses);
        when(geminiClient.askGemini(anyString()))
                .thenReturn("There are no expenses in the last 30 days, though your highest spending category is Food with Rs 700.00.");

        String result = service.answerQuery(2L,
                "How much did I spend in the last 30 days, and which category has the highest spending?");

        assertFalse(result.toLowerCase().contains("no expenses in the last 30 days"), result);
        assertTrue(result.contains("Rs 1000.00"), result);
        assertTrue(result.contains("Food"), result);
        assertTrue(result.contains("Rs 700.00"), result);
    }

    @Test
    void handlesNoExpensesInLast30DaysWhileOlderExpensesExist() {
        NaturalLanguageQueryService service = createService();
        List<Expense> olderExpenses = List.of(
                makeExpense("Flight", 4500.0, LocalDate.of(2026, 10, 10), "Travel")
        );

        when(expenseRepository.findByUserIdAndDateBetween(eq(2L), any(), any()))
                .thenReturn(olderExpenses);
        when(geminiClient.askGemini(anyString()))
                .thenReturn("AI service unavailable");

        String result = service.answerQuery(2L,
                "How much did I spend in the last 30 days, and which category has the highest spending?");

        assertTrue(result.contains("no recorded expenses in the last 30 days (2026-11-04 to 2026-12-04)"), result);
        assertTrue(result.contains("Rs 0.00"), result);
    }

    @Test
    void respectsExact30DayInclusiveBoundaryDates() {
        NaturalLanguageQueryService service = createService();
        List<Expense> expenses = List.of(
                makeExpense("Outside 30d", 999.0, LocalDate.of(2026, 11, 3), "Other"),  // 31 days ago -> excluded
                makeExpense("Start boundary", 200.0, LocalDate.of(2026, 11, 4), "Food"), // 30 days ago -> included
                makeExpense("End boundary", 300.0, LocalDate.of(2026, 12, 4), "Travel")  // today -> included
        );

        when(expenseRepository.findByUserIdAndDateBetween(eq(2L), any(), any()))
                .thenReturn(expenses);
        when(geminiClient.askGemini(anyString()))
                .thenReturn("AI service unavailable");

        String result = service.answerQuery(2L,
                "How much did I spend in the last 30 days, and which category has the highest spending?");

        assertTrue(result.contains("Rs 500.00"), result);
        assertTrue(result.contains("2 transaction(s)"), result);
        assertTrue(result.contains("Travel"), result);
        assertTrue(result.contains("Rs 300.00"), result);
        assertFalse(result.contains("999.00"), result);
    }

    @Test
    void returnsOnboardingMessageWhenUserHasZeroExpenses() {
        NaturalLanguageQueryService service = createService();
        when(expenseRepository.findByUserIdAndDateBetween(eq(2L), any(), any()))
                .thenReturn(Collections.emptyList());
        when(expenseRepository.findByUserId(2L))
                .thenReturn(Collections.emptyList());

        String result = service.answerQuery(2L, "How much did I spend in the last 30 days?");

        assertTrue(result.contains("haven't recorded any expenses yet"));
    }

    @Test
    void filtersStrictlyByNovember2026AndExcludesDecemberTransactions() {
        NaturalLanguageQueryService service = createService();
        List<Expense> novOnly = List.of(
                makeExpense("Bus fare", 300.0, LocalDate.of(2026, 11, 12), "Travel")
        );

        when(expenseRepository.findByUserIdAndDateBetween(
                eq(2L), eq(LocalDate.of(2026, 11, 1)), eq(LocalDate.of(2026, 11, 30))))
                .thenReturn(novOnly);
        when(geminiClient.askGemini(anyString()))
                .thenReturn("AI service unavailable");

        String result = service.answerQuery(2L, "What was my total spending in November 2026?");

        assertTrue(result.contains("Rs 300.00"), result);
        assertTrue(result.contains("1 recorded transaction(s)"), result);
        assertTrue(result.contains("November 2026"), result);
        assertFalse(result.contains("1000.00"), result);
    }

    @Test
    void sendsOnlyFilteredMonthDataToGeminiForMonthlyQuery() {
        NaturalLanguageQueryService service = createService();
        List<Expense> novOnly = List.of(
                makeExpense("Bus fare", 300.0, LocalDate.of(2026, 11, 12), "Travel")
        );

        when(expenseRepository.findByUserIdAndDateBetween(
                eq(2L), eq(LocalDate.of(2026, 11, 1)), eq(LocalDate.of(2026, 11, 30))))
                .thenReturn(novOnly);
        when(geminiClient.askGemini(anyString()))
                .thenReturn("In November 2026, you spent **Rs 300.00** across 1 transaction (Travel).");

        String result = service.answerQuery(2L, "What was my total spending in November 2026?");

        ArgumentCaptor<String> promptCaptor = ArgumentCaptor.forClass(String.class);
        verify(geminiClient).askGemini(promptCaptor.capture());
        String prompt = promptCaptor.getValue();

        assertTrue(prompt.contains("November 2026 (2026-11-01 to 2026-11-30): Total **Rs 300.00** across 1 transaction(s)"), prompt);
        assertTrue(prompt.contains("Travel: Rs 300.00"), prompt);
        assertFalse(prompt.contains("Grocery"), prompt);
        assertFalse(prompt.contains("Dinner"), prompt);
        assertFalse(prompt.contains("1000.00"), prompt);
        assertTrue(result.contains("Rs 300.00"));
    }

    @Test
    void filtersStrictlyByDecember2026() {
        NaturalLanguageQueryService service = createService();
        List<Expense> decOnly = List.of(
                makeExpense("Grocery", 500.0, LocalDate.of(2026, 12, 4), "Food"),
                makeExpense("Dinner", 200.0, LocalDate.of(2026, 12, 4), "Food")
        );

        when(expenseRepository.findByUserIdAndDateBetween(
                eq(2L), eq(LocalDate.of(2026, 12, 1)), eq(LocalDate.of(2026, 12, 31))))
                .thenReturn(decOnly);
        when(geminiClient.askGemini(anyString()))
                .thenReturn("AI service unavailable");

        String result = service.answerQuery(2L, "Spending in December 2026");

        assertTrue(result.contains("Rs 700.00"), result);
        assertTrue(result.contains("2 recorded transaction(s)"), result);
        assertTrue(result.contains("December 2026"), result);
    }

    @Test
    void returnsZeroForFoodExpensesInNovember2026WhenOnlyTravelExists() {
        NaturalLanguageQueryService service = createService();
        List<Expense> novOnly = List.of(
                makeExpense("Bus fare", 300.0, LocalDate.of(2026, 11, 12), "Travel")
        );

        when(expenseRepository.findByUserIdAndDateBetween(
                eq(2L), eq(LocalDate.of(2026, 11, 1)), eq(LocalDate.of(2026, 11, 30))))
                .thenReturn(novOnly);
        when(geminiClient.askGemini(anyString()))
                .thenReturn("AI service unavailable");

        String result = service.answerQuery(2L, "Food expenses in November 2026");

        assertTrue(result.contains("Rs 0.00"), result);
        assertTrue(result.contains("Food"), result);
        assertTrue(result.contains("November 2026"), result);
    }

    @Test
    void returnsAccurateTransactionCountForNovember2026() {
        NaturalLanguageQueryService service = createService();
        List<Expense> novOnly = List.of(
                makeExpense("Bus fare", 300.0, LocalDate.of(2026, 11, 12), "Travel")
        );

        when(expenseRepository.findByUserIdAndDateBetween(
                eq(2L), eq(LocalDate.of(2026, 11, 1)), eq(LocalDate.of(2026, 11, 30))))
                .thenReturn(novOnly);
        when(geminiClient.askGemini(anyString()))
                .thenReturn("AI service unavailable");

        String result = service.answerQuery(2L, "Number of transactions in November 2026");

        assertTrue(result.contains("1 transaction"), result);
        assertTrue(result.contains("Rs 300.00"), result);
        assertTrue(result.contains("November 2026"), result);
    }

    @Test
    void handlesEmptyMonthQueryCleanly() {
        NaturalLanguageQueryService service = createService();
        when(expenseRepository.findByUserIdAndDateBetween(
                eq(2L), eq(LocalDate.of(2026, 10, 1)), eq(LocalDate.of(2026, 10, 31))))
                .thenReturn(Collections.emptyList());

        String result = service.answerQuery(2L, "What was my total spending in October 2026?");

        assertTrue(result.contains("no recorded expenses in October 2026"), result);
        assertTrue(result.contains("Rs 0.00"), result);
        assertTrue(result.contains("0 transactions"), result);
    }

    @Test
    void fallsBackWhenGeminiResponseIsTruncatedFragment() {
        NaturalLanguageQueryService service = createService();
        List<Expense> novOnly = List.of(
                makeExpense("Bus fare", 300.0, LocalDate.of(2026, 11, 12), "Travel")
        );

        when(expenseRepository.findByUserIdAndDateBetween(
                eq(2L), eq(LocalDate.of(2026, 11, 1)), eq(LocalDate.of(2026, 11, 30))))
                .thenReturn(novOnly);
        when(geminiClient.askGemini(anyString()))
                .thenReturn("Based on your transactions, your total spending in November 202");

        String result = service.answerQuery(2L, "What was my total spending in November 2026?");

        assertFalse(result.endsWith("202"), result);
        assertTrue(result.contains("Rs 300.00"), result);
        assertTrue(result.contains("1 recorded transaction(s)"), result);
    }

    @Test
    void parsesMultipleRequestedMonthsIncludingSharedTrailingYear() {
        NaturalLanguageQueryService service = createService();

        List<YearMonth> explicitBoth = service.parseRequestedMonths(
                "Compare my spending in November 2026 and December 2026.",
                LocalDate.of(2026, 12, 4));
        assertEquals(List.of(YearMonth.of(2026, 11), YearMonth.of(2026, 12)), explicitBoth);

        List<YearMonth> sharedYear = service.parseRequestedMonths(
                "Compare spending in November and December 2026",
                LocalDate.of(2026, 12, 4));
        assertEquals(List.of(YearMonth.of(2026, 11), YearMonth.of(2026, 12)), sharedYear);
    }

    @Test
    void comparesNovemberAndDecemberDeterministicallyWhenGeminiUnavailable() {
        NaturalLanguageQueryService service = createService();
        List<Expense> novOnly = List.of(
                makeExpense("Bus fare", 300.0, LocalDate.of(2026, 11, 12), "Travel")
        );
        List<Expense> decOnly = List.of(
                makeExpense("Grocery", 500.0, LocalDate.of(2026, 12, 4), "Food"),
                makeExpense("Dinner", 200.0, LocalDate.of(2026, 12, 4), "Food")
        );

        when(expenseRepository.findByUserIdAndDateBetween(
                eq(2L), eq(LocalDate.of(2026, 11, 1)), eq(LocalDate.of(2026, 11, 30))))
                .thenReturn(novOnly);
        when(expenseRepository.findByUserIdAndDateBetween(
                eq(2L), eq(LocalDate.of(2026, 12, 1)), eq(LocalDate.of(2026, 12, 31))))
                .thenReturn(decOnly);
        when(geminiClient.askGemini(anyString()))
                .thenReturn("AI service unavailable");

        String result = service.answerQuery(2L, "Compare my spending in November 2026 and December 2026.");

        assertTrue(result.contains("November 2026"), result);
        assertTrue(result.contains("Rs 300.00"), result);
        assertTrue(result.contains("1 transaction"), result);
        assertTrue(result.contains("December 2026"), result);
        assertTrue(result.contains("Rs 700.00"), result);
        assertTrue(result.contains("2 transaction"), result);
        assertTrue(result.contains("Rs 400.00"), result);
        assertTrue(result.contains("133.33% higher"), result);
    }

    @Test
    void passesBothMonthsDataToGeminiAndRejectsHallucinatedMissingMonthResponse() {
        NaturalLanguageQueryService service = createService();
        List<Expense> novOnly = List.of(
                makeExpense("Bus fare", 300.0, LocalDate.of(2026, 11, 12), "Travel")
        );
        List<Expense> decOnly = List.of(
                makeExpense("Grocery", 500.0, LocalDate.of(2026, 12, 4), "Food"),
                makeExpense("Dinner", 200.0, LocalDate.of(2026, 12, 4), "Food")
        );

        when(expenseRepository.findByUserIdAndDateBetween(
                eq(2L), eq(LocalDate.of(2026, 11, 1)), eq(LocalDate.of(2026, 11, 30))))
                .thenReturn(novOnly);
        when(expenseRepository.findByUserIdAndDateBetween(
                eq(2L), eq(LocalDate.of(2026, 12, 1)), eq(LocalDate.of(2026, 12, 31))))
                .thenReturn(decOnly);
        when(geminiClient.askGemini(anyString()))
                .thenReturn("November spending was Rs 300.00 across 1 transaction. December data is not available.");

        String result = service.answerQuery(2L, "Compare my spending in November 2026 and December 2026.");

        ArgumentCaptor<String> promptCaptor = ArgumentCaptor.forClass(String.class);
        verify(geminiClient).askGemini(promptCaptor.capture());
        String prompt = promptCaptor.getValue();
        assertTrue(prompt.contains("November 2026"), prompt);
        assertTrue(prompt.contains("December 2026"), prompt);
        assertTrue(prompt.contains("Rs 300.00"), prompt);
        assertTrue(prompt.contains("Rs 700.00"), prompt);
        assertTrue(prompt.contains("Rs 400.00"), prompt);
        assertTrue(prompt.contains("133.33%"), prompt);

        assertFalse(result.toLowerCase().contains("not available"), result);
        assertTrue(result.contains("Rs 700.00"), result);
        assertTrue(result.contains("Rs 400.00"), result);
        assertTrue(result.contains("133.33% higher"), result);
    }

    @Test
    void comparesMonthsInReversedOrderAccurately() {
        NaturalLanguageQueryService service = createService();
        List<Expense> novOnly = List.of(
                makeExpense("Bus fare", 300.0, LocalDate.of(2026, 11, 12), "Travel")
        );
        List<Expense> decOnly = List.of(
                makeExpense("Grocery", 500.0, LocalDate.of(2026, 12, 4), "Food"),
                makeExpense("Dinner", 200.0, LocalDate.of(2026, 12, 4), "Food")
        );

        when(expenseRepository.findByUserIdAndDateBetween(
                eq(2L), eq(LocalDate.of(2026, 12, 1)), eq(LocalDate.of(2026, 12, 31))))
                .thenReturn(decOnly);
        when(expenseRepository.findByUserIdAndDateBetween(
                eq(2L), eq(LocalDate.of(2026, 11, 1)), eq(LocalDate.of(2026, 11, 30))))
                .thenReturn(novOnly);
        when(geminiClient.askGemini(anyString()))
                .thenReturn("AI service unavailable");

        String result = service.answerQuery(2L, "Compare my spending in December 2026 and November 2026.");

        assertTrue(result.contains("December 2026"), result);
        assertTrue(result.contains("Rs 700.00"), result);
        assertTrue(result.contains("November 2026"), result);
        assertTrue(result.contains("Rs 300.00"), result);
        assertTrue(result.contains("Rs 400.00"), result);
        assertTrue(result.contains("133.33% higher"), result);
    }

    @Test
    void comparesCategorySpendingAcrossTwoMonths() {
        NaturalLanguageQueryService service = createService();
        List<Expense> novOnly = List.of(
                makeExpense("Bus fare", 300.0, LocalDate.of(2026, 11, 12), "Travel")
        );
        List<Expense> decOnly = List.of(
                makeExpense("Grocery", 500.0, LocalDate.of(2026, 12, 4), "Food"),
                makeExpense("Dinner", 200.0, LocalDate.of(2026, 12, 4), "Food")
        );

        when(expenseRepository.findByUserIdAndDateBetween(
                eq(2L), eq(LocalDate.of(2026, 11, 1)), eq(LocalDate.of(2026, 11, 30))))
                .thenReturn(novOnly);
        when(expenseRepository.findByUserIdAndDateBetween(
                eq(2L), eq(LocalDate.of(2026, 12, 1)), eq(LocalDate.of(2026, 12, 31))))
                .thenReturn(decOnly);
        when(geminiClient.askGemini(anyString()))
                .thenReturn("AI service unavailable");

        String result = service.answerQuery(2L, "Compare food spending in November 2026 and December 2026");

        assertTrue(result.contains("Food"), result);
        assertTrue(result.contains("November 2026**: **Rs 0.00** across 0 transaction"), result);
        assertTrue(result.contains("December 2026**: **Rs 700.00** across 2 transaction"), result);
        assertTrue(result.contains("Difference**: **Rs 700.00**"), result);
        assertFalse(result.contains("Infinity"), result);
        assertFalse(result.contains("NaN"), result);
    }

    @Test
    void handlesEmptyMonthComparisonCleanly() {
        NaturalLanguageQueryService service = createService();
        List<Expense> novOnly = List.of(
                makeExpense("Bus fare", 300.0, LocalDate.of(2026, 11, 12), "Travel")
        );

        when(expenseRepository.findByUserIdAndDateBetween(
                eq(2L), eq(LocalDate.of(2026, 10, 1)), eq(LocalDate.of(2026, 10, 31))))
                .thenReturn(Collections.emptyList());
        when(expenseRepository.findByUserIdAndDateBetween(
                eq(2L), eq(LocalDate.of(2026, 11, 1)), eq(LocalDate.of(2026, 11, 30))))
                .thenReturn(novOnly);
        when(geminiClient.askGemini(anyString()))
                .thenReturn("AI service unavailable");

        String result = service.answerQuery(2L, "Compare October 2026 and November 2026");

        assertTrue(result.contains("October 2026**: **Rs 0.00** across 0 transaction"), result);
        assertTrue(result.contains("November 2026**: **Rs 300.00** across 1 transaction"), result);
        assertTrue(result.contains("Difference**: **Rs 300.00**"), result);
        assertFalse(result.contains("Infinity"), result);
        assertFalse(result.contains("NaN"), result);
    }

    @Test
    void calculatesDifferenceAndPercentageDecreaseAcrossMonths() {
        NaturalLanguageQueryService service = createService();
        List<Expense> octExpenses = List.of(
                makeExpense("Flight", 500.0, LocalDate.of(2026, 10, 15), "Travel")
        );
        List<Expense> novExpenses = List.of(
                makeExpense("Bus fare", 300.0, LocalDate.of(2026, 11, 12), "Travel")
        );

        when(expenseRepository.findByUserIdAndDateBetween(
                eq(2L), eq(LocalDate.of(2026, 10, 1)), eq(LocalDate.of(2026, 10, 31))))
                .thenReturn(octExpenses);
        when(expenseRepository.findByUserIdAndDateBetween(
                eq(2L), eq(LocalDate.of(2026, 11, 1)), eq(LocalDate.of(2026, 11, 30))))
                .thenReturn(novExpenses);
        when(geminiClient.askGemini(anyString()))
                .thenReturn("AI service unavailable");

        String result = service.answerQuery(2L, "Compare October 2026 and November 2026");

        assertTrue(result.contains("Rs 500.00"), result);
        assertTrue(result.contains("Rs 300.00"), result);
        assertTrue(result.contains("Difference**: **Rs 200.00**"), result);
        assertTrue(result.contains("40.00% lower"), result);
    }
}
