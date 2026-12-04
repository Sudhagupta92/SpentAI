package com.example.Ai_Expense_Tracker.ai;

import com.example.Ai_Expense_Tracker.entity.Category;
import com.example.Ai_Expense_Tracker.entity.User;
import com.example.Ai_Expense_Tracker.repository.CategoryRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class CategorySuggestionService {

    private final GeminiClient geminiClient;
    private final CategoryRepository categoryRepository;

    /**
     * Suggests a category using only global categories (when user is null).
     */
    public Category suggestCategory(String expenseDescription) {
        return suggestCategory(expenseDescription, null);
    }

    /**
     * Suggests a category scoped strictly to system categories (user == null)
     * plus the requesting user's own custom categories to prevent cross-user data leakage.
     */
    public Category suggestCategory(String expenseDescription, User user) {
        try {
            Long ownerId = (user != null) ? user.getId() : null;
            List<Category> accessibleCategories = categoryRepository.findAll().stream()
                    .filter(c -> c.getUser() == null
                            || (ownerId != null && c.getUser().getId().equals(ownerId)))
                    .collect(Collectors.toList());

            String categoryList = accessibleCategories.stream()
                    .map(Category::getName)
                    .collect(Collectors.joining(", "));

            String prompt;
            if (!accessibleCategories.isEmpty()) {
                prompt = "I have an expense: '" + expenseDescription + "'.\n" +
                        "Existing categories in my database: [" + categoryList + "].\n" +
                        "Rules:\n" +
                        "1. If any existing category fits well, return EXACTLY that name (same spelling)\n" +
                        "2. If no existing category fits, suggest a SHORT new category name (1-3 words)\n" +
                        "3. Reply with ONLY the category name. Nothing else. No explanation.\n" +
                        "Category:";
            } else {
                prompt = "I have an expense: '" + expenseDescription + "'.\n" +
                        "Suggest a SHORT category name (1-3 words) for this expense.\n" +
                        "Reply with ONLY the category name. Nothing else.\n" +
                        "Category:";
            }

            String suggestedName = geminiClient.askGemini(prompt).trim();
            log.debug("Gemini suggested category '{}' for user {}", suggestedName, ownerId);

            if (suggestedName.contains("Rate limit") ||
                    suggestedName.contains("unavailable") ||
                    suggestedName.contains("Could not") ||
                    suggestedName.contains("Error") ||
                    suggestedName.isEmpty()) {
                log.warn("Gemini unavailable - returning null");
                return null;
            }

            Category exactMatch = accessibleCategories.stream()
                    .filter(c -> c.getName().equalsIgnoreCase(suggestedName))
                    .findFirst()
                    .orElse(null);

            if (exactMatch != null) {
                return exactMatch;
            }

            Category partialMatch = accessibleCategories.stream()
                    .filter(c ->
                            suggestedName.toLowerCase().contains(c.getName().toLowerCase()) ||
                                    c.getName().toLowerCase().contains(suggestedName.toLowerCase())
                    )
                    .findFirst()
                    .orElse(null);

            if (partialMatch != null) {
                return partialMatch;
            }

            log.info("Creating new category '{}' for user {}", suggestedName, ownerId);
            Category newCategory = new Category();
            newCategory.setName(suggestedName);
            newCategory.setUser(user);
            return categoryRepository.save(newCategory);

        } catch (Exception e) {
            log.error("Category suggestion failed: {}", e.getMessage());
            return null;
        }
    }
}