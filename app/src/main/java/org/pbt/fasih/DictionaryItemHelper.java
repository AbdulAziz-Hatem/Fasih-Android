package org.pbt.fasih;

import android.content.Context;
import android.content.ContextWrapper;
import android.os.Bundle;
import android.view.Menu;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.PopupMenu;

import androidx.recyclerview.widget.RecyclerView;

/**
 * Row behaviour of the user dictionary list: a tap edits the entry, a long press opens an
 * edit/delete menu, and screen readers get "edit" and "delete" as custom actions.
 */
public final class DictionaryItemHelper {
    private static final int MENU_EDIT = 1;
    private static final int MENU_DELETE = 2;

    private DictionaryItemHelper() {
    }

    public static void bindViewHolder(View view, final RecyclerView.ViewHolder holder,
                                      final DictionaryActivity.OnItemLongClickListener fallback) {
        if (view == null || holder == null) {
            return;
        }
        view.setOnClickListener(v -> {
            int position = holder.getAdapterPosition();
            if (position != RecyclerView.NO_POSITION) {
                performEdit(resolveActions(v.getContext()), fallback, position);
            }
        });
        view.setOnLongClickListener(v -> {
            int position = holder.getAdapterPosition();
            if (position == RecyclerView.NO_POSITION) {
                return false;
            }
            showPopupMenu(v, resolveActions(v.getContext()), fallback, position);
            return true;
        });
        view.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                if (info == null) {
                    return;
                }
                Context context = host.getContext();
                String edit = context.getString(R.string.dict_edit);
                String delete = context.getString(R.string.dict_delete);
                // The click action is labelled "edit"; the view ids double as custom action ids.
                info.addAction(new AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, edit));
                info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.tv_original, edit));
                info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.id.tv_replacement, delete));
            }

            @Override
            public boolean performAccessibilityAction(View host, int action, Bundle args) {
                if (action == R.id.tv_original) {
                    int position = holder.getAdapterPosition();
                    if (position == RecyclerView.NO_POSITION) {
                        return false;
                    }
                    performEdit(resolveActions(host.getContext()), fallback, position);
                    return true;
                }
                if (action == R.id.tv_replacement) {
                    int position = holder.getAdapterPosition();
                    if (position == RecyclerView.NO_POSITION) {
                        return false;
                    }
                    performDelete(resolveActions(host.getContext()), fallback, position);
                    return true;
                }
                return super.performAccessibilityAction(host, action, args);
            }
        });
    }

    private static DictionaryItemActions resolveActions(Context context) {
        Context current = context;
        while (current instanceof ContextWrapper) {
            if (current instanceof DictionaryItemActions) {
                return (DictionaryItemActions) current;
            }
            current = ((ContextWrapper) current).getBaseContext();
        }
        return current instanceof DictionaryItemActions ? (DictionaryItemActions) current : null;
    }

    private static void performEdit(DictionaryItemActions actions,
                                    DictionaryActivity.OnItemLongClickListener fallback, int position) {
        if (actions != null) {
            actions.editAt(position);
        } else if (fallback != null) {
            fallback.onItemLongClick(position);
        }
    }

    private static void performDelete(DictionaryItemActions actions,
                                      DictionaryActivity.OnItemLongClickListener fallback, int position) {
        if (actions != null) {
            actions.deleteAt(position);
        } else if (fallback != null) {
            fallback.onItemLongClick(position);
        }
    }

    private static void showPopupMenu(View anchor, final DictionaryItemActions actions,
                                      final DictionaryActivity.OnItemLongClickListener fallback, final int position) {
        PopupMenu popup = new PopupMenu(anchor.getContext(), anchor);
        Menu menu = popup.getMenu();
        menu.add(Menu.NONE, MENU_EDIT, 0, R.string.dict_edit);
        menu.add(Menu.NONE, MENU_DELETE, 1, R.string.dict_delete);
        popup.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            if (id == MENU_EDIT) {
                performEdit(actions, fallback, position);
                return true;
            }
            if (id == MENU_DELETE) {
                performDelete(actions, fallback, position);
                return true;
            }
            return false;
        });
        popup.show();
    }
}
