package org.pbt.fasih;

import android.content.Intent;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ListView;
import android.widget.TextView;
import com.google.android.material.appbar.MaterialToolbar;
import androidx.appcompat.app.AppCompatActivity;
import java.util.ArrayList;
import java.util.List;

public class VoiceLanguagesActivity extends AppCompatActivity {
    private LanguageAdapter adapter;
    private final List<VoiceCatalogData.LanguageSpec> languages = new ArrayList<>();
    private ListView listView;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_voice_languages);

        MaterialToolbar toolbar = (MaterialToolbar) findViewById(R.id.vm_toolbar);
        if (toolbar != null) {
            toolbar.setTitle(R.string.choose_language_title);
            setSupportActionBar(toolbar);
            toolbar.setNavigationOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    finish();
                }
            });
            PlayButtonHelper.forceToolbarWhiteTitle(toolbar);
        }

        this.listView = (ListView) findViewById(R.id.vm_list);
        this.adapter = new LanguageAdapter();
        if (this.listView != null) {
            this.listView.setAdapter(this.adapter);
        }
        reloadLanguages();
    }

    @Override
    public void onResume() {
        super.onResume();
        reloadLanguages();
    }

    private void reloadLanguages() {
        this.languages.clear();
        List<VoiceCatalogData.LanguageSpec> loaded = VoiceCatalog.getLanguages(this);
        if (loaded != null) {
            this.languages.addAll(loaded);
            VoiceSortHelper.sortLanguagesWithInstalledFirst(this, this.languages);
        }
        if (this.adapter != null) {
            this.adapter.notifyDataSetChanged();
        }
    }

    private class LanguageAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return VoiceLanguagesActivity.this.languages.size();
        }

        @Override
        public Object getItem(int position) {
            return VoiceLanguagesActivity.this.languages.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            if (convertView == null) {
                convertView = LayoutInflater.from(VoiceLanguagesActivity.this)
                        .inflate(R.layout.item_voice_card, parent, false);
            }
            final VoiceCatalogData.LanguageSpec lang = VoiceLanguagesActivity.this.languages.get(position);
            String titleStr = VoiceCatalog.getLocalizedLanguageName(VoiceLanguagesActivity.this, lang.id);
            TextView titleTv = (TextView) convertView.findViewById(R.id.vm_item_title);
            TextView subTv = (TextView) convertView.findViewById(R.id.vm_item_subtitle);
            if (titleTv != null) {
                titleTv.setText(titleStr);
            }
            if (subTv != null) {
                subTv.setText("");
                subTv.setVisibility(View.GONE);
            }
            convertView.setContentDescription(titleStr);
            convertView.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Intent i = new Intent(VoiceLanguagesActivity.this, VoicesListActivity.class);
                    i.putExtra(VoicesListActivity.EXTRA_LANG_ID, lang.id);
                    VoiceLanguagesActivity.this.startActivity(i);
                }
            });
            return convertView;
        }
    }
}
