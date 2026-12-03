package org.pbt.fasih;

/** Actions a dictionary row can trigger on its host screen (positions are display positions). */
public interface DictionaryItemActions {
    void deleteAt(int position);

    void editAt(int position);
}
