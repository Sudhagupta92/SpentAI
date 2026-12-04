import { useState, useEffect, useMemo } from 'react';
import { useAuth } from '../context/AuthContext';
import {
  getCategories,
  getAllExpenses,
  createCategory,
  updateCategory,
  deleteCategory,
  getCategoryColor,
} from '../api/api';
import { toast } from 'sonner';
import { Card, CardContent, CardHeader, CardTitle, CardDescription } from '../components/ui/card';
import { Button } from '../components/ui/button';
import { Input } from '../components/ui/input';
import { Label } from '../components/ui/label';
import { Textarea } from '../components/ui/textarea';
import { Badge } from '../components/ui/badge';
import { Skeleton } from '../components/ui/skeleton';
import {
  Dialog,
  DialogContent,
  DialogHeader,
  DialogTitle,
  DialogDescription,
  DialogFooter,
} from '../components/ui/dialog';
import {
  AlertDialog,
  AlertDialogAction,
  AlertDialogCancel,
  AlertDialogContent,
  AlertDialogDescription,
  AlertDialogFooter,
  AlertDialogHeader,
  AlertDialogTitle,
} from '../components/ui/alert-dialog';
import {
  Tag,
  Plus,
  Edit2,
  Trash2,
  Loader2,
  RefreshCw,
  AlertCircle,
  AlertTriangle,
} from 'lucide-react';

export default function Categories() {
  const { user } = useAuth();
  const [categories, setCategories] = useState([]);
  const [expenses, setExpenses] = useState([]);
  const [isLoading, setIsLoading] = useState(true);
  const [loadError, setLoadError] = useState(null);

  // Add/Edit Dialog State
  const [formOpen, setFormOpen] = useState(false);
  const [editingCategory, setEditingCategory] = useState(null);
  const [formData, setFormData] = useState({ name: '', description: '' });
  const [formError, setFormError] = useState('');
  const [isSaving, setIsSaving] = useState(false);

  // Delete Confirmation State
  const [deleteTarget, setDeleteTarget] = useState(null);
  const [isDeleting, setIsDeleting] = useState(false);

  const loadData = async () => {
    if (!user?.id) return;
    setIsLoading(true);
    setLoadError(null);
    try {
      const [catsData, expData] = await Promise.all([
        getCategories(user.id),
        getAllExpenses(user.id),
      ]);
      setCategories(Array.isArray(catsData) ? catsData : []);
      setExpenses(Array.isArray(expData) ? expData : []);
    } catch (error) {
      const msg = error?.message || 'Unable to load your categories right now.';
      setLoadError(msg);
      toast.error(msg);
    } finally {
      setIsLoading(false);
    }
  };

  useEffect(() => {
    loadData();
  }, [user?.id]);

  // Count how many logged expenses currently reference each category name
  const expenseCountsByCategory = useMemo(() => {
    const counts = {};
    expenses.forEach((exp) => {
      const key = (exp.categoryName || '').trim().toLowerCase();
      if (key) {
        counts[key] = (counts[key] || 0) + 1;
      }
    });
    return counts;
  }, [expenses]);

  const getUsageCount = (catName) => {
    if (!catName) return 0;
    return expenseCountsByCategory[catName.trim().toLowerCase()] || 0;
  };

  const openCreateDialog = () => {
    setEditingCategory(null);
    setFormData({ name: '', description: '' });
    setFormError('');
    setFormOpen(true);
  };

  const openEditDialog = (category) => {
    setEditingCategory(category);
    setFormData({
      name: category.name || '',
      description: category.description || '',
    });
    setFormError('');
    setFormOpen(true);
  };

  const handleSaveCategory = async (e) => {
    e.preventDefault();
    const trimmedName = formData.name.trim();
    const trimmedDesc = formData.description.trim();

    if (!trimmedName) {
      setFormError('Category name is required.');
      return;
    }
    if (trimmedName.length > 60) {
      setFormError('Category name must be 60 characters or fewer.');
      return;
    }

    const duplicate = categories.some(
      (c) =>
        c.name.trim().toLowerCase() === trimmedName.toLowerCase() &&
        (!editingCategory || c.id !== editingCategory.id)
    );
    if (duplicate) {
      setFormError(`A category named "${trimmedName}" already exists.`);
      return;
    }

    setFormError('');
    setIsSaving(true);
    try {
      if (editingCategory) {
        const updated = await updateCategory(editingCategory.id, {
          name: trimmedName,
          description: trimmedDesc,
        });
        setCategories((prev) =>
          prev.map((c) => (c.id === editingCategory.id ? updated : c))
        );
        // Keep in-memory expense counts synchronized if category was renamed
        if (editingCategory.name.trim().toLowerCase() !== updated.name.trim().toLowerCase()) {
          setExpenses((prev) =>
            prev.map((exp) =>
              exp.categoryName?.trim().toLowerCase() === editingCategory.name.trim().toLowerCase()
                ? { ...exp, categoryName: updated.name }
                : exp
            )
          );
        }
        toast.success(`Category "${updated.name}" updated.`);
      } else {
        const created = await createCategory(user.id, {
          name: trimmedName,
          description: trimmedDesc,
        });
        setCategories((prev) => [...prev, created]);
        toast.success(`Category "${created.name}" created.`);
      }
      setFormOpen(false);
    } catch (error) {
      const msg = error?.message || 'Could not save category. Please try again.';
      setFormError(msg);
      toast.error(msg);
    } finally {
      setIsSaving(false);
    }
  };

  const handleConfirmDelete = async () => {
    if (!deleteTarget) return;
    setIsDeleting(true);
    try {
      await deleteCategory(deleteTarget.id);
      setCategories((prev) => prev.filter((c) => c.id !== deleteTarget.id));
      toast.success(`Category "${deleteTarget.name}" deleted.`);
      setDeleteTarget(null);
    } catch (error) {
      toast.error(error?.message || 'Could not delete category. Please try again.');
    } finally {
      setIsDeleting(false);
    }
  };

  const deleteUsageCount = deleteTarget ? getUsageCount(deleteTarget.name) : 0;

  return (
    <div className="max-w-5xl mx-auto space-y-6 animate-fade-in text-foreground antialiased">
      {/* Header */}
      <div className="flex flex-col sm:flex-row justify-between items-start sm:items-center gap-4">
        <div>
          <h1 className="text-2xl sm:text-3xl font-bold tracking-tight">Categories</h1>
          <p className="text-xs sm:text-sm text-muted-foreground mt-0.5">
            Organize and manage your personal expense categories.
          </p>
        </div>
        <Button
          onClick={openCreateDialog}
          className="w-full sm:w-auto rounded-xl font-bold h-10 px-4 cursor-pointer"
          disabled={isLoading}
        >
          <Plus className="mr-2 h-4 w-4" />
          Add Category
        </Button>
      </div>

      {/* Loading State */}
      {isLoading && (
        <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 gap-4">
          {[...Array(6)].map((_, idx) => (
            <Card key={idx} className="rounded-2xl border-border/60">
              <CardContent className="p-5 space-y-3">
                <div className="flex items-center justify-between">
                  <Skeleton className="h-5 w-32 rounded" />
                  <Skeleton className="h-5 w-16 rounded-full" />
                </div>
                <Skeleton className="h-4 w-3/4 rounded" />
                <div className="flex justify-end gap-2 pt-2">
                  <Skeleton className="h-8 w-16 rounded-lg" />
                  <Skeleton className="h-8 w-16 rounded-lg" />
                </div>
              </CardContent>
            </Card>
          ))}
        </div>
      )}

      {/* Error State */}
      {!isLoading && loadError && (
        <Card className="rounded-2xl border-destructive/30 bg-destructive/5">
          <CardContent className="p-8 text-center space-y-4">
            <AlertCircle className="h-10 w-10 text-destructive mx-auto" />
            <div className="space-y-1">
              <h2 className="text-base font-bold text-foreground">Unable to load categories</h2>
              <p className="text-xs text-muted-foreground max-w-md mx-auto">{loadError}</p>
            </div>
            <Button variant="outline" onClick={loadData} className="rounded-xl h-9 text-xs font-semibold gap-2">
              <RefreshCw className="h-3.5 w-3.5" />
              Try Again
            </Button>
          </CardContent>
        </Card>
      )}

      {/* Empty State */}
      {!isLoading && !loadError && categories.length === 0 && (
        <Card className="border-2 border-dashed border-border/80 bg-muted/5 rounded-2xl">
          <CardContent className="p-12 sm:p-16 text-center space-y-4">
            <div className="h-12 w-12 rounded-xl bg-card border border-border flex items-center justify-center mx-auto text-muted-foreground/60">
              <Tag className="h-5 w-5" />
            </div>
            <div className="space-y-1">
              <h3 className="text-base font-bold text-foreground">No categories yet</h3>
              <p className="text-xs text-muted-foreground max-w-sm mx-auto leading-relaxed">
                Create your first custom category to keep your spending neatly organized.
              </p>
            </div>
            <Button onClick={openCreateDialog} className="rounded-xl font-bold h-10 px-5">
              <Plus className="mr-2 h-4 w-4" />
              Create Category
            </Button>
          </CardContent>
        </Card>
      )}

      {/* Category Cards Grid */}
      {!isLoading && !loadError && categories.length > 0 && (
        <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 gap-4">
          {categories.map((cat) => {
            const color = getCategoryColor(cat.name);
            const usageCount = getUsageCount(cat.name);

            return (
              <Card
                key={cat.id}
                className="rounded-2xl border-border/70 shadow-xs hover:border-border transition-colors flex flex-col justify-between"
              >
                <CardHeader className="pb-3">
                  <div className="flex items-start justify-between gap-2">
                    <div className="flex items-center gap-2.5 min-w-0">
                      <span
                        className="w-3 h-3 rounded-full shrink-0"
                        style={{ backgroundColor: color }}
                      />
                      <CardTitle className="text-base font-bold truncate" title={cat.name}>
                        {cat.name}
                      </CardTitle>
                    </div>
                    <Badge
                      variant="outline"
                      className="rounded-full px-2.5 py-0.5 text-[10px] font-bold shrink-0"
                      style={{
                        borderColor: `${color}40`,
                        color,
                        backgroundColor: `${color}12`,
                      }}
                    >
                      {usageCount === 0
                        ? 'Unused'
                        : `${usageCount} ${usageCount === 1 ? 'expense' : 'expenses'}`}
                    </Badge>
                  </div>
                  <CardDescription className="text-xs line-clamp-2 min-h-[1.25rem] mt-1">
                    {cat.description?.trim() ? cat.description : 'No description provided'}
                  </CardDescription>
                </CardHeader>
                <CardContent className="pt-0">
                  <div className="flex items-center justify-end gap-2 pt-3 border-t border-border/40">
                    <Button
                      size="sm"
                      variant="ghost"
                      className="h-8 px-2.5 text-xs font-medium rounded-lg text-muted-foreground hover:text-foreground gap-1.5"
                      onClick={() => openEditDialog(cat)}
                    >
                      <Edit2 className="h-3.5 w-3.5" />
                      Edit
                    </Button>
                    <Button
                      size="sm"
                      variant="ghost"
                      className="h-8 px-2.5 text-xs font-medium rounded-lg text-destructive hover:text-destructive hover:bg-destructive/10 gap-1.5"
                      onClick={() => setDeleteTarget(cat)}
                    >
                      <Trash2 className="h-3.5 w-3.5" />
                      Delete
                    </Button>
                  </div>
                </CardContent>
              </Card>
            );
          })}
        </div>
      )}

      {/* Add / Edit Category Modal */}
      <Dialog open={formOpen} onOpenChange={(open) => !isSaving && setFormOpen(open)}>
        <DialogContent className="w-[calc(100vw-2rem)] max-w-md mx-auto rounded-2xl p-5 sm:p-6">
          <DialogHeader>
            <DialogTitle className="text-lg font-bold tracking-tight">
              {editingCategory ? 'Edit Category' : 'Add Category'}
            </DialogTitle>
            <DialogDescription className="text-xs">
              {editingCategory
                ? 'Update the name or description of your category.'
                : 'Create a category for grouping your expenses.'}
            </DialogDescription>
          </DialogHeader>

          <form onSubmit={handleSaveCategory} className="space-y-4 py-1">
            <div className="space-y-1.5">
              <Label htmlFor="cat-name" className="text-xs font-bold">
                Category Name
              </Label>
              <Input
                id="cat-name"
                value={formData.name}
                onChange={(e) => {
                  setFormData((p) => ({ ...p, name: e.target.value }));
                  if (formError) setFormError('');
                }}
                placeholder="e.g., Groceries, Subscriptions, Rent"
                maxLength={60}
                disabled={isSaving}
                className={formError ? 'border-destructive rounded-xl h-10' : 'rounded-xl h-10'}
              />
              {formError && <p className="text-xs font-medium text-destructive">{formError}</p>}
            </div>

            <div className="space-y-1.5">
              <Label htmlFor="cat-desc" className="text-xs font-bold">
                Description (Optional)
              </Label>
              <Textarea
                id="cat-desc"
                value={formData.description}
                onChange={(e) => setFormData((p) => ({ ...p, description: e.target.value }))}
                placeholder="Brief note about what belongs in this category..."
                rows={3}
                disabled={isSaving}
                className="rounded-xl resize-none text-sm"
              />
            </div>

            <DialogFooter className="flex flex-col-reverse sm:flex-row gap-2 pt-2">
              <Button
                type="button"
                variant="outline"
                onClick={() => setFormOpen(false)}
                disabled={isSaving}
                className="rounded-xl h-10 font-semibold w-full sm:w-auto"
              >
                Cancel
              </Button>
              <Button
                type="submit"
                disabled={isSaving}
                className="rounded-xl h-10 font-semibold w-full sm:w-auto"
              >
                {isSaving && <Loader2 className="mr-2 h-4 w-4 animate-spin" />}
                {isSaving ? 'Saving...' : editingCategory ? 'Save Changes' : 'Create Category'}
              </Button>
            </DialogFooter>
          </form>
        </DialogContent>
      </Dialog>

      {/* Safe Delete Confirmation Dialog */}
      <AlertDialog
        open={!!deleteTarget}
        onOpenChange={(open) => !isDeleting && !open && setDeleteTarget(null)}
      >
        <AlertDialogContent className="w-[calc(100vw-2rem)] max-w-md mx-auto rounded-2xl p-5 sm:p-6">
          <AlertDialogHeader>
            <AlertDialogTitle className="text-lg font-bold tracking-tight">
              Delete Category &ldquo;{deleteTarget?.name}&rdquo;?
            </AlertDialogTitle>
            <AlertDialogDescription asChild>
              <div className="space-y-3 text-xs text-muted-foreground leading-relaxed">
                {deleteUsageCount > 0 ? (
                  <div className="flex items-start gap-2.5 p-3 rounded-xl bg-amber-500/10 border border-amber-500/20 text-amber-600 dark:text-amber-400">
                    <AlertTriangle className="h-4 w-4 shrink-0 mt-0.5" />
                    <span>
                      This category is currently assigned to <strong>{deleteUsageCount}</strong>{' '}
                      {deleteUsageCount === 1 ? 'expense' : 'expenses'}. Deleting it will unlink
                      this category from those expenses (they will appear as <strong>Other</strong>
                      ), and <strong>none of your expense records will be deleted</strong>.
                    </span>
                  </div>
                ) : (
                  <p>
                    This category has no associated expenses and will be permanently removed from your
                    category list.
                  </p>
                )}
              </div>
            </AlertDialogDescription>
          </AlertDialogHeader>
          <AlertDialogFooter className="flex flex-col-reverse sm:flex-row gap-2 mt-2">
            <AlertDialogCancel
              disabled={isDeleting}
              className="rounded-xl h-10 font-semibold w-full sm:w-auto"
            >
              Cancel
            </AlertDialogCancel>
            <AlertDialogAction
              onClick={(e) => {
                e.preventDefault();
                handleConfirmDelete();
              }}
              disabled={isDeleting}
              className="bg-destructive hover:bg-destructive/90 text-white rounded-xl h-10 font-semibold w-full sm:w-auto"
            >
              {isDeleting && <Loader2 className="mr-2 h-4 w-4 animate-spin" />}
              {isDeleting ? 'Deleting...' : 'Delete Category'}
            </AlertDialogAction>
          </AlertDialogFooter>
        </AlertDialogContent>
      </AlertDialog>
    </div>
  );
}
