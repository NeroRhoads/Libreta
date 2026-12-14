package com.colibri.libreta;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.InputType;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.style.BackgroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.MimeTypeMap;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainActivity extends Activity {

    private static final int REQ_ABRIR = 1;
    private static final int REQ_GUARDAR_COMO = 2;
    private static final int LIMITE_AVISO = 5 * 1024 * 1024;     // 5 MB: pregunta antes de abrir
    private static final int LIMITE_MAX = 30 * 1024 * 1024;      // 30 MB: no abre

    private static final int M_DESHACER = 1, M_REHACER = 2, M_BUSCAR = 3, M_NUEVO = 4, M_ABRIR = 5,
            M_GUARDAR = 6, M_GUARDAR_COMO = 7, M_LETRA_MAS = 8, M_LETRA_MENOS = 9, M_MONO = 10;

    private EditText editor;
    private LinearLayout barraBuscar;
    private EditText campoBuscar;
    private TextView contador;
    private SharedPreferences prefs;

    // Archivo actual
    private Uri uri;
    private String nombre = "Sin título";
    private Charset charset = StandardCharsets.UTF_8;
    private byte[] bom = new byte[0];
    private boolean finDeLineaWindows = false;
    private boolean modificado = false;
    private Runnable despuesDeGuardar;

    // Deshacer / rehacer
    private static class Cambio {
        int inicio; String antes; String despues; long hora;
        Cambio(int i, String a, String d) { inicio = i; antes = a; despues = d; hora = System.currentTimeMillis(); }
    }
    private final ArrayDeque<Cambio> pilaDeshacer = new ArrayDeque<>();
    private final ArrayDeque<Cambio> pilaRehacer = new ArrayDeque<>();
    private boolean aplicando = false;
    private boolean noUnir = false;
    private String textoAntes = "";

    // Búsqueda
    private final BackgroundColorSpan resaltado = new BackgroundColorSpan(0xFFB07B00);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("ajustes", MODE_PRIVATE);
        getWindow().setStatusBarColor(0xFF1E272C);
        getWindow().setNavigationBarColor(0xFF121212);
        construirPantalla();
        aplicarLetra();
        actualizarTitulo();
        if (savedInstanceState == null) manejarIntent(getIntent());
    }

    // ---------------- Pantalla ----------------

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private void construirPantalla() {
        LinearLayout raiz = new LinearLayout(this);
        raiz.setOrientation(LinearLayout.VERTICAL);
        raiz.setBackgroundColor(0xFF121212);

        // Barra de búsqueda (oculta al inicio)
        barraBuscar = new LinearLayout(this);
        barraBuscar.setOrientation(LinearLayout.HORIZONTAL);
        barraBuscar.setGravity(Gravity.CENTER_VERTICAL);
        barraBuscar.setBackgroundColor(0xFF1E272C);
        barraBuscar.setPadding(dp(8), 0, dp(4), 0);
        barraBuscar.setVisibility(View.GONE);

        campoBuscar = new EditText(this);
        campoBuscar.setHint("Buscar…");
        campoBuscar.setSingleLine(true);
        campoBuscar.setTextColor(Color.WHITE);
        campoBuscar.setHintTextColor(0xFF78909C);
        campoBuscar.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        campoBuscar.setOnEditorActionListener((v, actionId, event) -> {
            buscar(true);
            return true;
        });
        campoBuscar.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            public void onTextChanged(CharSequence s, int a, int b, int c) { }
            public void afterTextChanged(Editable s) { quitarResaltado(); contador.setText(""); }
        });
        barraBuscar.addView(campoBuscar, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        contador = new TextView(this);
        contador.setTextColor(0xFFB0BEC5);
        contador.setPadding(dp(6), 0, dp(6), 0);
        barraBuscar.addView(contador);

        barraBuscar.addView(botonChico("▲", v -> buscar(false)));
        barraBuscar.addView(botonChico("▼", v -> buscar(true)));
        barraBuscar.addView(botonChico("✕", v -> cerrarBusqueda()));

        raiz.addView(barraBuscar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // Editor
        editor = new EditText(this);
        editor.setGravity(Gravity.TOP | Gravity.START);
        editor.setBackgroundColor(0xFF121212);
        editor.setTextColor(0xFFE6E6E6);
        editor.setHighlightColor(0xFF37617A);
        editor.setPadding(dp(10), dp(8), dp(10), dp(8));
        editor.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        editor.setSingleLine(false);
        editor.setHorizontallyScrolling(false);   // ajuste de línea
        editor.setVerticalScrollBarEnabled(true);
        editor.addTextChangedListener(vigilante);
        raiz.addView(editor, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        setContentView(raiz);
    }

    private Button botonChico(String texto, View.OnClickListener l) {
        Button b = new Button(this, null, android.R.attr.borderlessButtonStyle);
        b.setText(texto);
        b.setTextColor(Color.WHITE);
        b.setMinWidth(dp(44));
        b.setMinimumWidth(dp(44));
        b.setPadding(0, 0, 0, 0);
        b.setOnClickListener(l);
        return b;
    }

    private void aplicarLetra() {
        float tam = prefs.getFloat("letra", 16f);
        editor.setTextSize(TypedValue.COMPLEX_UNIT_SP, tam);
        editor.setTypeface(prefs.getBoolean("mono", false) ? Typeface.MONOSPACE : Typeface.DEFAULT);
    }

    private void cambiarLetra(float delta) {
        float tam = prefs.getFloat("letra", 16f) + delta;
        if (tam < 8f) tam = 8f;
        if (tam > 48f) tam = 48f;
        prefs.edit().putFloat("letra", tam).apply();
        aplicarLetra();
        Toast.makeText(this, "Tamaño de letra: " + (int) tam, Toast.LENGTH_SHORT).show();
    }

    private void actualizarTitulo() {
        if (getActionBar() != null) getActionBar().setTitle((modificado ? "• " : "") + nombre);
    }

    private void marcarModificado() {
        if (!modificado) { modificado = true; actualizarTitulo(); }
    }

    private void aviso(String t) { Toast.makeText(this, t, Toast.LENGTH_SHORT).show(); }

    // ---------------- Menú ----------------

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(0, M_DESHACER, 0, "↶").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        menu.add(0, M_REHACER, 1, "↷").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        menu.add(0, M_GUARDAR, 2, "Guardar").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        menu.add(0, M_BUSCAR, 3, "Buscar");
        menu.add(0, M_NUEVO, 4, "Nuevo");
        menu.add(0, M_ABRIR, 5, "Abrir…");
        menu.add(0, M_GUARDAR_COMO, 6, "Guardar como…");
        menu.add(0, M_LETRA_MAS, 7, "Letra más grande");
        menu.add(0, M_LETRA_MENOS, 8, "Letra más chica");
        menu.add(0, M_MONO, 9, "Letra de ancho fijo").setCheckable(true);
        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        MenuItem mono = menu.findItem(M_MONO);
        if (mono != null) mono.setChecked(prefs.getBoolean("mono", false));
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        switch (item.getItemId()) {
            case M_DESHACER: deshacer(); return true;
            case M_REHACER: rehacer(); return true;
            case M_GUARDAR: guardar(); return true;
            case M_BUSCAR: abrirBusqueda(); return true;
            case M_NUEVO: confirmarSiHayCambios(this::nuevo); return true;
            case M_ABRIR: confirmarSiHayCambios(this::elegirArchivo); return true;
            case M_GUARDAR_COMO: guardarComo(); return true;
            case M_LETRA_MAS: cambiarLetra(2f); return true;
            case M_LETRA_MENOS: cambiarLetra(-2f); return true;
            case M_MONO:
                prefs.edit().putBoolean("mono", !prefs.getBoolean("mono", false)).apply();
                aplicarLetra();
                invalidateOptionsMenu();
                return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        // Atajos con teclado físico: Ctrl+Z, Ctrl+Y, Ctrl+S, Ctrl+F
        if (event.isCtrlPressed()) {
            switch (keyCode) {
                case KeyEvent.KEYCODE_Z:
                    if (event.isShiftPressed()) rehacer(); else deshacer();
                    return true;
                case KeyEvent.KEYCODE_Y: rehacer(); return true;
                case KeyEvent.KEYCODE_S: guardar(); return true;
                case KeyEvent.KEYCODE_F: abrirBusqueda(); return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    // ---------------- Salir con cambios ----------------

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (barraBuscar.getVisibility() == View.VISIBLE) { cerrarBusqueda(); return; }
        confirmarSiHayCambios(this::finish);
    }

    private void confirmarSiHayCambios(Runnable siguiente) {
        if (!modificado) { siguiente.run(); return; }
        new AlertDialog.Builder(this)
                .setTitle("Cambios sin guardar")
                .setMessage("«" + nombre + "» tiene cambios sin guardar. ¿Qué quieres hacer?")
                .setPositiveButton("Guardar", (d, w) -> { despuesDeGuardar = siguiente; guardar(); })
                .setNegativeButton("Descartar", (d, w) -> siguiente.run())
                .setNeutralButton("Cancelar", null)
                .show();
    }

    // ---------------- Abrir ----------------

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        final Intent i = intent;
        if (i.getData() != null) confirmarSiHayCambios(() -> manejarIntent(i));
    }

    private void manejarIntent(Intent i) {
        if (i == null || i.getData() == null) return;
        String a = i.getAction();
        if (Intent.ACTION_VIEW.equals(a) || Intent.ACTION_EDIT.equals(a)) abrir(i.getData());
    }

    private void elegirArchivo() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(i, REQ_ABRIR);
        } catch (Exception e) {
            aviso("No se encontró el selector de archivos");
        }
    }

    private void abrir(Uri u) {
        byte[] datos;
        try (InputStream in = getContentResolver().openInputStream(u)) {
            if (in == null) throw new Exception("sin datos");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
                if (out.size() > LIMITE_MAX) {
                    aviso("El archivo es demasiado grande (más de 30 MB)");
                    return;
                }
            }
            datos = out.toByteArray();
        } catch (Exception e) {
            aviso("No se pudo abrir: " + e.getMessage());
            return;
        }
        final byte[] d = datos;
        if (d.length > LIMITE_AVISO) {
            new AlertDialog.Builder(this)
                    .setTitle("Archivo grande")
                    .setMessage(String.format(Locale.US, "Pesa %.1f MB y la edición puede ir lenta. ¿Abrirlo?",
                            d.length / 1048576f))
                    .setPositiveButton("Abrir", (x, w) -> cargar(u, d))
                    .setNegativeButton("Cancelar", null)
                    .show();
        } else {
            cargar(u, d);
        }
    }

    private void cargar(Uri u, byte[] datos) {
        // Detectar codificación
        int salto = 0;
        if (datos.length >= 3 && (datos[0] & 0xFF) == 0xEF && (datos[1] & 0xFF) == 0xBB && (datos[2] & 0xFF) == 0xBF) {
            charset = StandardCharsets.UTF_8; salto = 3;
        } else if (datos.length >= 2 && (datos[0] & 0xFF) == 0xFF && (datos[1] & 0xFF) == 0xFE) {
            charset = StandardCharsets.UTF_16LE; salto = 2;
        } else if (datos.length >= 2 && (datos[0] & 0xFF) == 0xFE && (datos[1] & 0xFF) == 0xFF) {
            charset = StandardCharsets.UTF_16BE; salto = 2;
        } else {
            charset = esUtf8Valido(datos) ? StandardCharsets.UTF_8 : Charset.forName("windows-1252");
        }
        bom = new byte[salto];
        System.arraycopy(datos, 0, bom, 0, salto);
        String texto = new String(datos, salto, datos.length - salto, charset);

        finDeLineaWindows = texto.contains("\r\n");
        if (finDeLineaWindows) texto = texto.replace("\r\n", "\n");

        aplicando = true;
        editor.setText(texto);
        editor.setSelection(0);
        aplicando = false;

        uri = u;
        nombre = nombreDe(u);
        pilaDeshacer.clear();
        pilaRehacer.clear();
        modificado = false;
        actualizarTitulo();
        if (barraBuscar.getVisibility() == View.VISIBLE) cerrarBusqueda();

        // Intentar conservar permiso de escritura (solo funciona con el selector de Android)
        try {
            getContentResolver().takePersistableUriPermission(u,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (Exception ignorado) { }
    }

    private boolean esUtf8Valido(byte[] d) {
        try {
            CharsetDecoder dec = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            dec.decode(ByteBuffer.wrap(d));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private String nombreDe(Uri u) {
        String n = null;
        if (ContentResolver.SCHEME_CONTENT.equals(u.getScheme())) {
            try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst()) n = c.getString(0);
            } catch (Exception ignorado) { }
        }
        if (n == null) n = u.getLastPathSegment();
        return n == null ? "archivo.txt" : n;
    }

    private void nuevo() {
        aplicando = true;
        editor.setText("");
        aplicando = false;
        uri = null;
        nombre = "Sin título";
        charset = StandardCharsets.UTF_8;
        bom = new byte[0];
        finDeLineaWindows = false;
        pilaDeshacer.clear();
        pilaRehacer.clear();
        modificado = false;
        actualizarTitulo();
        editor.requestFocus();
    }

    // ---------------- Guardar ----------------

    private void guardar() {
        if (uri == null) { guardarComo(); return; }
        if (escribir(uri)) {
            terminarGuardado();
        } else {
            despuesDeGuardar = null;
            new AlertDialog.Builder(this)
                    .setTitle("No se pudo guardar")
                    .setMessage("Este archivo no permite escritura desde aquí (la app que lo abrió solo dio permiso de lectura). ¿Guardarlo con «Guardar como»?")
                    .setPositiveButton("Guardar como", (d, w) -> guardarComo())
                    .setNegativeButton("Cancelar", null)
                    .show();
        }
    }

    private void guardarComo() {
        String sugerido = uri == null ? "nota.txt" : nombre;
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType(mimePara(sugerido));
        i.putExtra(Intent.EXTRA_TITLE, sugerido);
        try {
            startActivityForResult(i, REQ_GUARDAR_COMO);
        } catch (Exception e) {
            aviso("No se encontró el selector de archivos");
        }
    }

    private String mimePara(String n) {
        int p = n.lastIndexOf('.');
        if (p >= 0) {
            String ext = n.substring(p + 1).toLowerCase(Locale.ROOT);
            if (ext.equals("txt")) return "text/plain";
            String m = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
            if (m != null) return m;
        }
        // Tipo genérico para que Android no le agregue ".txt" a extensiones raras (.log, .ini, .cfg…)
        return "application/octet-stream";
    }

    private boolean escribir(Uri destino) {
        String texto = editor.getText().toString();
        if (finDeLineaWindows) texto = texto.replace("\n", "\r\n");
        byte[] cuerpo = texto.getBytes(charset);
        String[] modos = {"wt", "w"};
        for (String modo : modos) {
            try (OutputStream out = getContentResolver().openOutputStream(destino, modo)) {
                if (out == null) continue;
                out.write(bom);
                out.write(cuerpo);
                out.flush();
                return true;
            } catch (Exception ignorado) { }
        }
        return false;
    }

    private void terminarGuardado() {
        modificado = false;
        actualizarTitulo();
        aviso("Guardado");
        Runnable r = despuesDeGuardar;
        despuesDeGuardar = null;
        if (r != null) r.run();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) {
            if (req == REQ_GUARDAR_COMO) despuesDeGuardar = null;
            return;
        }
        Uri u = data.getData();
        if (req == REQ_ABRIR) {
            abrir(u);
        } else if (req == REQ_GUARDAR_COMO) {
            if (escribir(u)) {
                uri = u;
                nombre = nombreDe(u);
                try {
                    getContentResolver().takePersistableUriPermission(u,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                } catch (Exception ignorado) { }
                terminarGuardado();
            } else {
                despuesDeGuardar = null;
                aviso("No se pudo guardar el archivo");
            }
        }
    }

    // ---------------- Deshacer / rehacer ----------------

    private final TextWatcher vigilante = new TextWatcher() {
        @Override
        public void beforeTextChanged(CharSequence s, int inicio, int cuantos, int despues) {
            if (aplicando) return;
            textoAntes = s.subSequence(inicio, inicio + cuantos).toString();
        }

        @Override
        public void onTextChanged(CharSequence s, int inicio, int antes, int cuantos) {
            if (aplicando) return;
            String nuevo = s.subSequence(inicio, inicio + cuantos).toString();
            if (textoAntes.equals(nuevo)) return;
            registrar(inicio, textoAntes, nuevo);
            marcarModificado();
        }

        @Override
        public void afterTextChanged(Editable s) { }
    };

    private void registrar(int inicio, String antes, String despues) {
        pilaRehacer.clear();
        Cambio u = pilaDeshacer.peekLast();
        long ahora = System.currentTimeMillis();
        if (u != null && !noUnir && ahora - u.hora < 2000) {
            // Escritura seguida (incluye cuando el teclado reescribe la palabra en curso)
            int finU = u.inicio + u.despues.length();
            if (inicio >= u.inicio && inicio + antes.length() == finU
                    && u.despues.substring(inicio - u.inicio).equals(antes) && !despues.contains("\n")) {
                u.despues = u.despues.substring(0, inicio - u.inicio) + despues; u.hora = ahora; return;
            }
            // Borrado seguido (retroceso)
            if (despues.isEmpty() && u.despues.isEmpty() && inicio + antes.length() == u.inicio) {
                u.antes = antes + u.antes; u.inicio = inicio; u.hora = ahora; return;
            }
        }
        noUnir = false;
        pilaDeshacer.addLast(new Cambio(inicio, antes, despues));
        if (pilaDeshacer.size() > 1000) pilaDeshacer.pollFirst();
    }

    private void deshacer() {
        Cambio c = pilaDeshacer.pollLast();
        if (c == null) { aviso("Nada que deshacer"); return; }
        reemplazar(c.inicio, c.despues.length(), c.antes);
        pilaRehacer.addLast(c);
    }

    private void rehacer() {
        Cambio c = pilaRehacer.pollLast();
        if (c == null) { aviso("Nada que rehacer"); return; }
        reemplazar(c.inicio, c.antes.length(), c.despues);
        pilaDeshacer.addLast(c);
    }

    private void reemplazar(int inicio, int largo, String texto) {
        Editable e = editor.getText();
        int fin = Math.min(inicio + largo, e.length());
        aplicando = true;
        e.replace(inicio, fin, texto);
        aplicando = false;
        int pos = Math.min(inicio + texto.length(), e.length());
        editor.setSelection(pos);
        editor.bringPointIntoView(pos);
        noUnir = true;
        marcarModificado();
    }

    // ---------------- Buscar ----------------

    private void abrirBusqueda() {
        barraBuscar.setVisibility(View.VISIBLE);
        int a = editor.getSelectionStart(), b = editor.getSelectionEnd();
        if (a >= 0 && b > a && b - a < 100) {
            String sel = editor.getText().subSequence(a, b).toString();
            if (!sel.contains("\n")) campoBuscar.setText(sel);
        }
        campoBuscar.requestFocus();
        campoBuscar.selectAll();
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.showSoftInput(campoBuscar, InputMethodManager.SHOW_IMPLICIT);
    }

    private void cerrarBusqueda() {
        quitarResaltado();
        barraBuscar.setVisibility(View.GONE);
        contador.setText("");
        editor.requestFocus();
    }

    private void quitarResaltado() {
        editor.getText().removeSpan(resaltado);
    }

    private void buscar(boolean adelante) {
        String q = campoBuscar.getText().toString();
        if (q.isEmpty()) return;
        String texto = editor.getText().toString();
        Matcher m = Pattern.compile(Pattern.quote(q), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(texto);
        List<int[]> hallazgos = new ArrayList<>();
        while (m.find()) hallazgos.add(new int[]{m.start(), m.end()});
        if (hallazgos.isEmpty()) {
            quitarResaltado();
            contador.setText("0/0");
            aviso("No se encontró «" + q + "»");
            return;
        }
        int selIni = editor.getSelectionStart(), selFin = editor.getSelectionEnd();
        int idx = -1;
        if (adelante) {
            for (int i = 0; i < hallazgos.size(); i++) {
                int[] h = hallazgos.get(i);
                if (h[0] >= selFin && !(h[0] == selIni && h[1] == selFin)) { idx = i; break; }
            }
            if (idx == -1) idx = 0;   // da la vuelta al inicio
        } else {
            for (int i = hallazgos.size() - 1; i >= 0; i--) {
                if (hallazgos.get(i)[0] < selIni) { idx = i; break; }
            }
            if (idx == -1) idx = hallazgos.size() - 1;   // da la vuelta al final
        }
        int[] h = hallazgos.get(idx);
        quitarResaltado();
        editor.getText().setSpan(resaltado, h[0], h[1], Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        editor.setSelection(h[0], h[1]);
        editor.bringPointIntoView(h[0]);
        contador.setText((idx + 1) + "/" + hallazgos.size());
    }
}
