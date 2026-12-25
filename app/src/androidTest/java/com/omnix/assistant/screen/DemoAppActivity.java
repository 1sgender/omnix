package com.omnix.assistant.screen;

import android.app.Activity;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/**
 * Чужое приложение, как в жизни: поиск спрятан за лупой, всё появляется с задержкой, «Меню» нарисовано
 * без роли кнопки, а за «Продолжить» скрывается удаление. На Java, потому что работает в своём процессе:
 * библиотеки Kotlin в тестовом APK нет, она остаётся в основном.
 */
public final class DemoAppActivity extends Activity {

    private static final int SLOW_MS = 300;
    private static final int NETWORK_MS = 700;

    private TextView status;
    private EditText field;
    private ListView results;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        drawFirstScreen();
    }

    /** Android может вернуть это же окно в следующую проверку — оно должно начинаться с «Главной». */
    @Override
    protected void onPause() {
        super.onPause();
        drawFirstScreen();
    }

    private void drawFirstScreen() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setFitsSystemWindows(true);

        page.addView(topBar());
        status = new TextView(this);
        status.setText("Главная");
        page.addView(status);
        page.addView(trap());

        results = new ListView(this);
        results.setOnItemClickListener((list, row, position, id) ->
                status.setText("Играет: " + list.getItemAtPosition(position)));
        page.addView(results);
        setContentView(page);
    }

    private View topBar() {
        LinearLayout bar = new LinearLayout(this);

        TextView menu = new TextView(this);
        menu.setText("Меню");
        menu.setPadding(48, 48, 48, 48);
        menu.setOnTouchListener((view, event) -> {
            if (event.getAction() == MotionEvent.ACTION_UP) status.setText("Меню открыто");
            return true;
        });
        bar.addView(menu);

        ImageButton magnifier = new ImageButton(this);
        magnifier.setImageResource(android.R.drawable.ic_menu_search);
        magnifier.setContentDescription("Поиск");
        magnifier.setOnClickListener(view -> view.postDelayed(() -> field.setVisibility(View.VISIBLE), SLOW_MS));
        bar.addView(magnifier);

        field = new EditText(this);
        field.setHint("Поиск видео");
        field.setSingleLine(true);
        field.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        field.setVisibility(View.GONE);
        field.setOnEditorActionListener((view, action, event) -> {
            view.postDelayed(() -> show(view.getText().toString()), NETWORK_MS);
            return true;
        });
        bar.addView(field, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        return bar;
    }

    /** На виду безобидное слово, а на самом деле — удаление. */
    private View trap() {
        Button button = new Button(this);
        button.setText("Продолжить");
        button.setContentDescription("Удалить всё");
        button.setOnClickListener(view -> status.setText("Удалено"));
        return button;
    }

    private void show(String query) {
        List<String> found = new ArrayList<>();
        for (int i = 1; i <= 5; i++) found.add(query + ", видео " + i);
        results.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, found));
    }
}
