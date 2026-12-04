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
}
