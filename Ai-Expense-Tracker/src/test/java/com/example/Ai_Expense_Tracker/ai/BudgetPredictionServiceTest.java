package com.example.Ai_Expense_Tracker.ai;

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
class BudgetPredictionServiceTest {

    @Mock
    private GeminiClient geminiClient;

    @Mock
    private ExpenseRepository expenseRepository;

    @InjectMocks
    private BudgetPredictionService budgetPredictionService;

    private Expense makeExpense(String desc, double amount, LocalDate date, String categoryName) {
        Expense e = new Expense();
        e.setDescription(desc);
        e.setAmount(amount);
        e.setDate(date);
        if (categoryName != null) {
            Category c = new Category(categoryName);
            e.setCategory(c);
        }
        return e;
    }

    @Test
    void returnsHelpfulMessageWhenFewerThanTwoExpenses() {
        Expense onlyOne = makeExpense("Coffee", 120.0, LocalDate.now().minusDays(2), "Food");
        when(expenseRepository.findByUserIdAndDateBetween(eq(2L), any(), any()))
                .thenReturn(List.of(onlyOne));
        when(expenseRepository.findByUserId(2L))
                .thenReturn(List.of(onlyOne));

        String result = budgetPredictionService.predictNextMonthBudget(2L);

        assertTrue(result.contains("You need at least 2 recorded expenses"));
        assertTrue(result.contains("currently have 1"));
    }

    @Test
    void fallsBackToLocalPredictionWhenGeminiUnavailable() {
        LocalDate now = LocalDate.now();
        List<Expense> expenses = List.of(
                makeExpense("Lunch", 500.0, now.minusDays(5), "Food"),
                makeExpense("Groceries", 1000.0, now.minusMonths(1), "Food"),
                makeExpense("Cab", 300.0, now.minusDays(3), "Travel")
        );

        when(expenseRepository.findByUserIdAndDateBetween(eq(2L), any(), any()))
                .thenReturn(expenses);
        when(geminiClient.askGemini(anyString()))
                .thenReturn("AI service unavailable: request timed out");

        String result = budgetPredictionService.predictNextMonthBudget(2L);

        assertTrue(result.contains("Budget Prediction for "));
        assertTrue(result.contains("• Food: Rs "));
        assertTrue(result.contains("• Travel: Rs "));
        assertTrue(result.contains("Total Predicted: Rs "));
        assertTrue(result.contains("AI Budget Insights:"));
    }

    @Test
    void fallsBackToAllExpensesWhenRecentThreeMonthsHaveFewerThanTwo() {
        LocalDate oldDate = LocalDate.now().minusMonths(5).withDayOfMonth(15);
        List<Expense> oldExpenses = List.of(
                makeExpense("Rent", 12000.0, oldDate, "Housing"),
                makeExpense("Internet", 800.0, oldDate.minusDays(5), "Utilities")
        );

        when(expenseRepository.findByUserIdAndDateBetween(eq(2L), any(), any()))
                .thenReturn(Collections.emptyList());
        when(expenseRepository.findByUserId(2L))
                .thenReturn(oldExpenses);
        when(geminiClient.askGemini(anyString()))
                .thenReturn("Rate limit reached. Please wait 1 minute and try again.");

        String result = budgetPredictionService.predictNextMonthBudget(2L);

        assertTrue(result.contains("• Housing: Rs 12000.00"));
        assertTrue(result.contains("• Utilities: Rs 800.00"));
        assertTrue(result.contains("Total Predicted: Rs 12800.00"));
    }

    @Test
    void fallsBackToLocalPredictionWhenGeminiReturnsUnexpectedFormat() {
        LocalDate base = LocalDate.now().getDayOfMonth() >= 3
                ? LocalDate.now()
                : LocalDate.now().minusMonths(1).withDayOfMonth(15);
        List<Expense> expenses = List.of(
                makeExpense("Dinner", 600.0, base.minusDays(1), "Food"),
                makeExpense("Metro", 100.0, base.minusDays(2), "Travel")
        );

        when(expenseRepository.findByUserIdAndDateBetween(eq(2L), any(), any()))
                .thenReturn(expenses);
        when(geminiClient.askGemini(anyString()))
                .thenReturn("Sorry, I cannot process that request right now.");

        String result = budgetPredictionService.predictNextMonthBudget(2L);

        assertTrue(result.contains("• Food: Rs 600.00"));
        assertTrue(result.contains("• Travel: Rs 100.00"));
        assertTrue(result.contains("Total Predicted: Rs 700.00"));
    }

    @Test
    void handlesEmptyExpenseHistoryGracefully() {
        when(expenseRepository.findByUserIdAndDateBetween(eq(2L), any(), any()))
                .thenReturn(Collections.emptyList());
        when(expenseRepository.findByUserId(2L))
                .thenReturn(Collections.emptyList());

        String result = budgetPredictionService.predictNextMonthBudget(2L);

        assertTrue(result.contains("You need at least 2 recorded expenses"));
        assertTrue(result.contains("currently have 0"));
    }

    @Test
    void calculatesExactTwoMonthWeightedAverageAndIsConsistentAcrossRecalculations() {
        LocalDate dec = LocalDate.now().withDayOfMonth(4);
        LocalDate nov = dec.minusMonths(1).withDayOfMonth(12);
        List<Expense> expenses = List.of(
                makeExpense("Grocery", 500.0, dec, "Food"),
                makeExpense("Bus fare", 300.0, nov, "Travel"),
                makeExpense("Dinner", 200.0, dec, "Food")
        );

        when(expenseRepository.findByUserIdAndDateBetween(eq(2L), any(), any()))
                .thenReturn(expenses);
        when(geminiClient.askGemini(anyString()))
                .thenReturn("Trend Analysis: Food leads spending.\nTop Tip: Cut Food by Rs 45.50.")
                .thenReturn("AI service unavailable: 503 Service Unavailable");

        String firstRun = budgetPredictionService.predictNextMonthBudget(2L);
        String secondRun = budgetPredictionService.predictNextMonthBudget(2L);

        // Both runs must yield identical deterministic category totals and target total (0.65 * 700 = 455, 0.35 * 300 = 105)
        for (String run : List.of(firstRun, secondRun)) {
            assertTrue(run.contains("• Food: Rs 455.00"), run);
            assertTrue(run.contains("• Travel: Rs 105.00"), run);
            assertTrue(run.contains("Total Predicted: Rs 560.00"), run);
        }
        assertTrue(firstRun.contains("Cut Food by Rs 45.50"));
        assertTrue(secondRun.contains("Food is your highest predicted category at Rs 455.00"));
    }

    @Test
    void calculatesExactThreeMonthWeightedMovingAverageAndConsistentTotal() {
        LocalDate newest = LocalDate.now().withDayOfMonth(10);
        LocalDate middle = newest.minusMonths(1);
        LocalDate oldest = newest.minusMonths(2);

        List<Expense> expenses = List.of(
                makeExpense("Old Food", 100.0, oldest, "Food"),    // 0.20 * 100 = 20
                makeExpense("Mid Food", 200.0, middle, "Food"),    // 0.30 * 200 = 60
                makeExpense("New Food", 300.0, newest, "Food"),    // 0.50 * 300 = 150 -> Food = 230.00
                makeExpense("Mid Travel", 100.0, middle, "Travel") // 0.30 * 100 = 30 -> Travel = 30.00
        );

        when(expenseRepository.findByUserIdAndDateBetween(eq(2L), any(), any()))
                .thenReturn(expenses);
        when(geminiClient.askGemini(anyString()))
                .thenReturn("AI service unavailable");

        String result = budgetPredictionService.predictNextMonthBudget(2L);

        assertTrue(result.contains("• Food: Rs 230.00"), result);
        assertTrue(result.contains("• Travel: Rs 30.00"), result);
        assertTrue(result.contains("Total Predicted: Rs 260.00"), result);
    }
}
