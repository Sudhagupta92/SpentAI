package com.example.Ai_Expense_Tracker.ai;

import com.example.Ai_Expense_Tracker.dto.InsightResponseDTO;
import com.example.Ai_Expense_Tracker.entity.Category;
import com.example.Ai_Expense_Tracker.entity.Expense;
import com.example.Ai_Expense_Tracker.repository.ExpenseRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SpendingInsightServiceTest {

    @Mock
    private GeminiClient geminiClient;

    @Mock
    private ExpenseRepository expenseRepository;

    @InjectMocks
    private SpendingInsightService spendingInsightService;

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
    void returnsOnboardingMessageWhenNoRecentExpenses() {
        when(expenseRepository.findByUserIdAndDateBetween(eq(2L), any(), any()))
                .thenReturn(Collections.emptyList());

        InsightResponseDTO result = spendingInsightService.getSpendingInsights(2L);

        assertEquals(0.0, result.getTotalSpent());
        assertEquals(0L, result.getTotalTransactions());
        assertEquals(0.0, result.getDailyAverage());
        assertTrue(result.getInsights().contains("haven't added any expenses in the last 30 days"));
    }

    @Test
    void fallsBackToLocalInsightsWhenGeminiUnavailable() {
        LocalDate today = LocalDate.now();
        List<Expense> expenses = List.of(
                makeExpense("Grocery", 500.0, today, "Food"),
                makeExpense("Dinner", 200.0, today, "Food"),
                makeExpense("Bus fare", 300.0, today.minusDays(22), "Travel")
        );

        when(expenseRepository.findByUserIdAndDateBetween(eq(2L), any(), any()))
                .thenReturn(expenses);
        when(geminiClient.askGemini(anyString()))
                .thenReturn("AI service unavailable: 503 Service Unavailable");

        InsightResponseDTO result = spendingInsightService.getSpendingInsights(2L);

        assertEquals(1000.0, result.getTotalSpent(), 0.001);
        assertEquals(3L, result.getTotalTransactions());
        assertEquals(1000.0 / 30.0, result.getDailyAverage(), 0.001);
        assertFalse(result.getInsights().contains("running a bit slow"));

        String[] lines = result.getInsights().split("\n");
        assertEquals(5, lines.length);
        assertTrue(result.getInsights().contains("Food"));
        assertTrue(result.getInsights().contains("700.00"));
        assertTrue(result.getInsights().contains("Grocery"));
        assertTrue(result.getInsights().contains("Travel"));
        assertTrue(result.getInsights().contains("300.00"));
        assertTrue(result.getInsights().contains("Bus fare"));
        assertTrue(result.getInsights().contains("Rs 70"));
    }

    @Test
    void returnsGeminiInsightsWhenAvailable() {
        LocalDate today = LocalDate.now();
        List<Expense> expenses = List.of(
                makeExpense("Grocery", 500.0, today, "Food"),
                makeExpense("Bus fare", 300.0, today.minusDays(5), "Travel")
        );
        String aiResponse = "Line one about Food and Grocery.\nLine two about Travel.\nLine three about frequency.\nLine four saving Rs 50.\nLine five cheer!";

        when(expenseRepository.findByUserIdAndDateBetween(eq(2L), any(), any()))
                .thenReturn(expenses);
        when(geminiClient.askGemini(anyString()))
                .thenReturn(aiResponse);

        InsightResponseDTO result = spendingInsightService.getSpendingInsights(2L);

        assertEquals(aiResponse, result.getInsights());
        assertEquals(800.0, result.getTotalSpent(), 0.001);
        assertEquals(2L, result.getTotalTransactions());
    }

    @Test
    void handlesUncategorizedExpensesInFallbackWithoutError() {
        LocalDate today = LocalDate.now();
        List<Expense> expenses = List.of(
                makeExpense("Hardware store", 400.0, today, null)
        );

        when(expenseRepository.findByUserIdAndDateBetween(eq(2L), any(), any()))
                .thenReturn(expenses);
        when(geminiClient.askGemini(anyString()))
                .thenReturn("Could not read AI response");

        InsightResponseDTO result = spendingInsightService.getSpendingInsights(2L);

        assertEquals(400.0, result.getTotalSpent(), 0.001);
        assertEquals(1L, result.getTotalTransactions());
        assertTrue(result.getInsights().contains("Hardware store"));
        assertTrue(result.getInsights().contains("uncategorized"));
    }

    @Test
    void fallsBackToLocalInsightsWhenGeminiReturnsSingleLineError() {
        LocalDate today = LocalDate.now();
        List<Expense> expenses = List.of(
                makeExpense("Grocery", 700.0, today, "Food"),
                makeExpense("Bus fare", 300.0, today, "Travel")
        );

        when(expenseRepository.findByUserIdAndDateBetween(eq(2L), any(), any()))
                .thenReturn(expenses);
        when(geminiClient.askGemini(anyString()))
                .thenReturn("Error 500 internal server problem");

        InsightResponseDTO result = spendingInsightService.getSpendingInsights(2L);

        assertEquals(5, result.getInsights().split("\n").length);
        assertTrue(result.getInsights().contains("Food"));
    }

    @Test
    void handlesInvalidUserIdSafely() {
        InsightResponseDTO result = spendingInsightService.getSpendingInsights(null);

        assertEquals(0.0, result.getTotalSpent());
        assertTrue(result.getInsights().contains("Unable to identify your user account"));
    }

    @Test
    void recommendsOneRupeeSavingForTenRupeesFoodSpendingWithLast30DaysText() {
        LocalDate today = LocalDate.now();
        List<Expense> expenses = List.of(
                makeExpense("Tea", 10.0, today, "Food")
        );

        when(expenseRepository.findByUserIdAndDateBetween(eq(2L), any(), any()))
                .thenReturn(expenses);
        when(geminiClient.askGemini(anyString()))
                .thenReturn("AI service unavailable");

        InsightResponseDTO result = spendingInsightService.getSpendingInsights(2L);

        assertEquals(10.0, result.getTotalSpent(), 0.001);
        assertEquals(1L, result.getTotalTransactions());
        assertTrue(result.getInsights().contains("save around Rs 1!"), result.getInsights());
        assertFalse(result.getInsights().contains("Rs 10!"), result.getInsights());
        assertTrue(result.getInsights().toLowerCase().contains("last 30 days"), result.getInsights());
        assertFalse(result.getInsights().toLowerCase().contains("monthly total"), result.getInsights());
    }

    @Test
    void recommendsFiftyRupeesSavingForFiveHundredRupeesSpending() {
        LocalDate today = LocalDate.now();
        List<Expense> expenses = List.of(
                makeExpense("Grocery", 500.0, today, "Food")
        );

        when(expenseRepository.findByUserIdAndDateBetween(eq(2L), any(), any()))
                .thenReturn(expenses);
        when(geminiClient.askGemini(anyString()))
                .thenReturn("AI service unavailable");

        InsightResponseDTO result = spendingInsightService.getSpendingInsights(2L);

        assertEquals(500.0, result.getTotalSpent(), 0.001);
        assertTrue(result.getInsights().contains("save around Rs 50!"), result.getInsights());
        assertTrue(result.getInsights().toLowerCase().contains("last 30 days"), result.getInsights());
        assertFalse(result.getInsights().toLowerCase().contains("monthly total"), result.getInsights());
    }

    @Test
    void recommendsOneHundredRupeesSavingForOneThousandRupeesSpending() {
        LocalDate today = LocalDate.now();
        List<Expense> expenses = List.of(
                makeExpense("Supermarket", 1000.0, today, "Food")
        );

        when(expenseRepository.findByUserIdAndDateBetween(eq(2L), any(), any()))
                .thenReturn(expenses);
        when(geminiClient.askGemini(anyString()))
                .thenReturn("AI service unavailable");

        InsightResponseDTO result = spendingInsightService.getSpendingInsights(2L);

        assertEquals(1000.0, result.getTotalSpent(), 0.001);
        assertTrue(result.getInsights().contains("save around Rs 100!"), result.getInsights());
        assertTrue(result.getInsights().toLowerCase().contains("last 30 days"), result.getInsights());
    }

    @Test
    void neverRecommendsSavingsGreaterThanCalculatedPercentageAndRejectsInflatedGeminiSavings() {
        assertEquals(1.0, SpendingInsightService.calculateSavingRecommendation(10.0, 10.0), 0.0001);
        assertEquals(50.0, SpendingInsightService.calculateSavingRecommendation(500.0, 10.0), 0.0001);
        assertEquals(100.0, SpendingInsightService.calculateSavingRecommendation(1000.0, 10.0), 0.0001);
        assertEquals(1.6, SpendingInsightService.calculateSavingRecommendation(16.0, 10.0), 0.0001);
        assertEquals(0.5, SpendingInsightService.calculateSavingRecommendation(5.0, 10.0), 0.0001);
        assertEquals(0.0, SpendingInsightService.calculateSavingRecommendation(0.0, 10.0), 0.0001);
        assertEquals(0.0, SpendingInsightService.calculateSavingRecommendation(-50.0, 10.0), 0.0001);
        assertEquals(0.0, SpendingInsightService.calculateSavingRecommendation(Double.NaN, 10.0), 0.0001);

        LocalDate today = LocalDate.now();
        when(expenseRepository.findByUserIdAndDateBetween(eq(2L), any(), any()))
                .thenReturn(List.of(makeExpense("Tea", 10.0, today, "Food")));
        when(geminiClient.askGemini(anyString()))
                .thenReturn("Line 1 Tea spent.\nLine 2 only 1 purchase.\nLine 3 simple habits.\nLine 4 reduce Food by 10% to save Rs 500.\nLine 5 keep going!");

        InsightResponseDTO result = spendingInsightService.getSpendingInsights(2L);
        assertFalse(result.getInsights().contains("Rs 500"), result.getInsights());
        assertTrue(result.getInsights().contains("save around Rs 1!"), result.getInsights());
    }

    @Test
    void handlesZeroSpendingSafelyWithoutErrors() {
        LocalDate today = LocalDate.now();
        when(expenseRepository.findByUserIdAndDateBetween(eq(2L), any(), any()))
                .thenReturn(List.of(makeExpense("Zero sample", 0.0, today, "Food")));

        InsightResponseDTO result = spendingInsightService.getSpendingInsights(2L);

        assertEquals(0.0, result.getTotalSpent(), 0.001);
        assertEquals(0L, result.getTotalTransactions());
        assertEquals(0.0, result.getDailyAverage(), 0.001);
        assertTrue(result.getInsights().contains("last 30 days"), result.getInsights());
    }
}
