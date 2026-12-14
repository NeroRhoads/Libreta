package com.colibri.libreta;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.format.DateFormat;
import android.text.style.BackgroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.MimeTypeMap;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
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
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainActivity extends Activity {

    private static final int REQ_ABRIR = 1;
    private static final int REQ_GUARDAR_COMO = 2;
    private static final int REQ_CARPETA = 3;
    private static final int LIMITE_AVISO = 5 * 1024 * 1024;     // 5 MB: pregunta antes de abrir
    private static final int LIMITE_MAX = 30 * 1024 * 1024;      // 30 MB: no abre

    private static final int M_DESHACER = 1, M_REHACER = 2, M_BUSCAR = 3, M_NUEVO = 4, M_ABRIR = 5,
            M_GUARDAR = 6, M_GUARDAR_COMO = 7, M_LETRA_MAS = 8, M_LETRA_MENOS = 9, M_MONO = 10,
            M_EXPLORADOR = 11, M_CODIF = 12, M_SALTOS = 13, M_MODO = 14, M_COPIAR_TODO = 15,
            M_CARPETA = 20, M_NUEVO_AQUI = 21, M_TODOS = 22, M_ACTUALIZAR = 23, M_IR_EDITOR = 24;

    private static final String PROVEEDOR = "com.android.externalstorage.documents";

    // Extensiones que se consideran texto en el explorador
    private static final Set<String> EXT_TEXTO = new HashSet<>(Arrays.asList(
            "txt", "text", "md", "markdown", "log", "csv", "tsv", "json", "xml", "html", "htm",
            "ini", "cfg", "conf", "config", "yaml", "yml", "toml", "properties", "prop", "env",
            "sh", "bat", "cmd", "ps1", "py", "java", "kt", "kts", "gradle", "js", "ts", "css",
            "sql", "c", "h", "cpp", "hpp", "cs", "php", "rb", "go", "rs", "lua", "srt", "sub",
            "vtt", "nfo", "diz", "reg", "inf", "lst", "m3u", "m3u8", "gpx", "kml", "svg", "tex", "rtf"));

    private static final String[] NOMBRES_CODIF = {
            "UTF-8", "UTF-8 con BOM", "UTF-16 LE (Windows Unicode)", "UTF-16 BE", "Windows-1252 (ANSI)"};
    private static final String[] NOMBRES_SALTOS = {
            "Windows (CRLF)", "Linux / Android / macOS / iOS (LF)", "Mac antiguo (CR)"};
    private static final String[] VALORES_SALTOS = {"\r\n", "\n", "\r"};

    private SharedPreferences prefs;

    // Vistas
    private LinearLayout vistaEditor, vistaExplorador;
    private EditText editor;
    private LinearLayout barraBuscar;
    private EditText campoBuscar;
    private TextView contador, estado;
    private TextView rutaTxt, vacioTxt;
    private Button botonAcceso;
    private final Adaptador adaptador = new Adaptador();
    private boolean enExplorador = false;
    private boolean abiertoDesdeFuera = false;

    // Archivo actual
    private Uri uri;
    private String nombre = "Sin título";
    private Charset charset = StandardCharsets.UTF_8;
    private byte[] bom = new byte[0];
    private String saltos = "\n";
    private byte[] bytesOriginales;
    private boolean modificado = false;
    private boolean soloLectura = false;   // los archivos abren en solo lectura; ✏️ para editar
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

    // Explorador
    private static class Item {
        String id, nombre, mime; long tam, fecha; boolean carpeta, subir;
    }
    private Uri raiz;                                        // carpeta con permiso (árbol)
    private final ArrayList<String[]> ruta = new ArrayList<>();   // {docId, nombre}
    private List<Item> items = new ArrayList<>();
    private int generacion = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("ajustes", MODE_PRIVATE);
        getWindow().setStatusBarColor(0xFF1E272C);
        getWindow().setNavigationBarColor(0xFF121212);
        construirPantalla();
        aplicarLetra();
        actualizarEstado();
        if (savedInstanceState == null) {
            Intent i = getIntent();
            if (i != null && i.getData() != null) {
                mostrarEditor();
                manejarIntent(i);
            } else {
                mostrarExplorador();
            }
        } else {
            mostrarEditor();
        }
    }

    // =====================================================================
    // Pantalla
    // =====================================================================

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private void construirPantalla() {
        LinearLayout raizVista = new LinearLayout(this);
        raizVista.setOrientation(LinearLayout.VERTICAL);
        raizVista.setBackgroundColor(0xFF121212);

        // ---------- Editor ----------
        vistaEditor = new LinearLayout(this);
        vistaEditor.setOrientation(LinearLayout.VERTICAL);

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
        vistaEditor.addView(barraBuscar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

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
        // En solo lectura se bloquea cualquier cambio (teclado, pegar, cortar), pero se puede seleccionar y copiar
        editor.setFilters(new InputFilter[]{(src, st, en, dest, dst, den) ->
                (soloLectura && !aplicando) ? dest.subSequence(dst, den) : null});
        vistaEditor.addView(editor, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        estado = new TextView(this);
        estado.setTextColor(0xFF90A4AE);
        estado.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        estado.setBackgroundColor(0xFF1A2226);
        estado.setPadding(dp(10), dp(3), dp(10), dp(3));
        estado.setOnClickListener(v -> elegirCodificacion());
        vistaEditor.addView(estado);

        raizVista.addView(vistaEditor, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        // ---------- Explorador ----------
        vistaExplorador = new LinearLayout(this);
        vistaExplorador.setOrientation(LinearLayout.VERTICAL);
        vistaExplorador.setVisibility(View.GONE);

        rutaTxt = new TextView(this);
        rutaTxt.setTextColor(0xFFFFCA28);
        rutaTxt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        rutaTxt.setBackgroundColor(0xFF1E272C);
        rutaTxt.setPadding(dp(12), dp(8), dp(12), dp(8));
        rutaTxt.setSingleLine(true);
        rutaTxt.setEllipsize(TextUtils.TruncateAt.START);
        rutaTxt.setOnClickListener(v -> selectorCarpetas());
        vistaExplorador.addView(rutaTxt, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        vacioTxt = new TextView(this);
        vacioTxt.setTextColor(0xFFB0BEC5);
        vacioTxt.setGravity(Gravity.CENTER);
        vacioTxt.setPadding(dp(24), dp(32), dp(24), dp(12));
        vacioTxt.setVisibility(View.GONE);
        vistaExplorador.addView(vacioTxt);

        botonAcceso = new Button(this);
        botonAcceso.setText("Dar acceso a Documents");
        botonAcceso.setVisibility(View.GONE);
        botonAcceso.setOnClickListener(v -> pedirCarpeta(true));
        LinearLayout.LayoutParams lpBoton = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lpBoton.gravity = Gravity.CENTER_HORIZONTAL;
        vistaExplorador.addView(botonAcceso, lpBoton);

        ListView lista = new ListView(this);
        lista.setAdapter(adaptador);
        lista.setDivider(null);
        lista.setOnItemClickListener((p, v, pos, id) -> tocarItem(items.get(pos)));
        vistaExplorador.addView(lista, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        raizVista.addView(vistaExplorador, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        setContentView(raizVista);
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
        aviso("Tamaño de letra: " + (int) tam);
    }

    private void actualizarTitulo() {
        if (getActionBar() == null) return;
        getActionBar().setTitle(enExplorador ? "Libreta" : (modificado ? "• " : "") + (soloLectura ? "🔒 " : "") + nombre);
    }

    private void actualizarEstado() {
        estado.setText(NOMBRES_CODIF[indiceCodificacion()] + "  ·  " + NOMBRES_SALTOS[indiceSaltos()]);
    }

    private void marcarModificado() {
        if (!modificado) { modificado = true; actualizarTitulo(); invalidateOptionsMenu(); }
    }

    private void aviso(String t) { Toast.makeText(this, t, Toast.LENGTH_SHORT).show(); }

    private void ocultarTeclado() {
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(editor.getWindowToken(), 0);
    }

    private void mostrarEditor() {
        enExplorador = false;
        vistaExplorador.setVisibility(View.GONE);
        vistaEditor.setVisibility(View.VISIBLE);
        actualizarTitulo();
        invalidateOptionsMenu();
    }

    private void mostrarExplorador() {
        if (barraBuscar.getVisibility() == View.VISIBLE) cerrarBusqueda();
        ocultarTeclado();
        enExplorador = true;
        vistaEditor.setVisibility(View.GONE);
        vistaExplorador.setVisibility(View.VISIBLE);
        actualizarTitulo();
        invalidateOptionsMenu();
        if (raiz == null || !tienePermiso(raiz)) {
            raiz = null;
            String guardada = prefs.getString("carpeta_actual", null);
            if (guardada != null && tienePermiso(Uri.parse(guardada))) {
                abrirRaiz(Uri.parse(guardada));
                return;
            }
            List<Uri> carpetas = carpetasGuardadas();
            if (!carpetas.isEmpty()) { abrirRaiz(carpetas.get(0)); return; }
            sinAcceso();
            return;
        }
        cargarCarpeta();
    }

    // =====================================================================
    // Menú
    // =====================================================================

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        if (enExplorador) {
            menu.add(0, M_CARPETA, 0, "Carpeta").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
            menu.add(0, M_NUEVO_AQUI, 1, "Nuevo archivo aquí…");
            menu.add(0, M_TODOS, 2, "Mostrar todos los archivos").setCheckable(true)
                    .setChecked(prefs.getBoolean("todos", false));
            menu.add(0, M_ACTUALIZAR, 3, "Actualizar");
            menu.add(0, M_ABRIR, 4, "Abrir con el selector de Android…");
            menu.add(0, M_IR_EDITOR, 5, "Ir al editor");
        } else {
            menu.add(0, M_MODO, 0, soloLectura ? "✏️" : "👁").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
            if (!soloLectura) {
                menu.add(0, M_DESHACER, 0, "↶").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
                menu.add(0, M_REHACER, 1, "↷").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
            }
            if (!soloLectura || modificado)
                menu.add(0, M_GUARDAR, 2, "Guardar").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
            menu.add(0, M_COPIAR_TODO, 3, "Copiar todo");
            menu.add(0, M_EXPLORADOR, 3, "Explorador");
            menu.add(0, M_BUSCAR, 4, "Buscar");
            menu.add(0, M_NUEVO, 5, "Nuevo");
            menu.add(0, M_ABRIR, 6, "Abrir con el selector de Android…");
            menu.add(0, M_GUARDAR_COMO, 7, "Guardar como…");
            menu.add(0, M_CODIF, 8, "Codificación…");
            menu.add(0, M_SALTOS, 9, "Saltos de línea…");
            menu.add(0, M_LETRA_MAS, 10, "Letra más grande");
            menu.add(0, M_LETRA_MENOS, 11, "Letra más chica");
            menu.add(0, M_MONO, 12, "Letra de ancho fijo").setCheckable(true)
                    .setChecked(prefs.getBoolean("mono", false));
        }
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        switch (item.getItemId()) {
            case M_MODO: cambiarModo(); return true;
            case M_COPIAR_TODO: copiarTodo(); return true;
            case M_DESHACER: deshacer(); return true;
            case M_REHACER: rehacer(); return true;
            case M_GUARDAR: guardar(); return true;
            case M_EXPLORADOR: mostrarExplorador(); return true;
            case M_BUSCAR: abrirBusqueda(); return true;
            case M_NUEVO: confirmarSiHayCambios(() -> { nuevo(); mostrarEditor(); }); return true;
            case M_ABRIR: confirmarSiHayCambios(this::elegirArchivo); return true;
            case M_GUARDAR_COMO: revisarCodificacion(this::guardarComo); return true;
            case M_CODIF: elegirCodificacion(); return true;
            case M_SALTOS: elegirSaltos(); return true;
            case M_LETRA_MAS: cambiarLetra(2f); return true;
            case M_LETRA_MENOS: cambiarLetra(-2f); return true;
            case M_MONO:
                prefs.edit().putBoolean("mono", !prefs.getBoolean("mono", false)).apply();
                aplicarLetra();
                invalidateOptionsMenu();
                return true;
            case M_CARPETA: selectorCarpetas(); return true;
            case M_NUEVO_AQUI: nuevoArchivoAqui(); return true;
            case M_TODOS:
                prefs.edit().putBoolean("todos", !prefs.getBoolean("todos", false)).apply();
                invalidateOptionsMenu();
                cargarCarpeta();
                return true;
            case M_ACTUALIZAR: cargarCarpeta(); return true;
            case M_IR_EDITOR: mostrarEditor(); return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        // Atajos con teclado físico: Ctrl+Z, Ctrl+Y, Ctrl+S, Ctrl+F
        if (!enExplorador && event.isCtrlPressed()) {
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

    // =====================================================================
    // Botón atrás y cambios sin guardar
    // =====================================================================

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (enExplorador) {
            if (ruta.size() > 1) { ruta.remove(ruta.size() - 1); cargarCarpeta(); return; }
            confirmarSiHayCambios(this::finish);
            return;
        }
        if (barraBuscar.getVisibility() == View.VISIBLE) { cerrarBusqueda(); return; }
        if (abiertoDesdeFuera) confirmarSiHayCambios(this::finish);
        else mostrarExplorador();   // el texto se queda; puedes volver con "Ir al editor"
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

    // =====================================================================
    // Abrir
    // =====================================================================

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        final Intent i = intent;
        if (i.getData() != null) confirmarSiHayCambios(() -> manejarIntent(i));
    }

    private void manejarIntent(Intent i) {
        if (i == null || i.getData() == null) return;
        String a = i.getAction();
        if (Intent.ACTION_VIEW.equals(a) || Intent.ACTION_EDIT.equals(a)) {
            abiertoDesdeFuera = true;
            abrir(i.getData());
        }
    }

    private void elegirArchivo() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        Uri inicial = carpetaActualUri();
        if (inicial != null) i.putExtra(DocumentsContract.EXTRA_INITIAL_URI, inicial);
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
        StringBuilder razones = new StringBuilder();
        if (d.length > LIMITE_AVISO)
            razones.append(String.format(Locale.US, "Pesa %.1f MB y la edición puede ir lenta.\n\n", d.length / 1048576f));
        if (pareceBinario(d))
            razones.append("No parece un archivo de texto: puede verse con caracteres raros, y si lo guardas se puede dañar.\n\n");
        if (razones.length() > 0) {
            new AlertDialog.Builder(this)
                    .setTitle("¿Abrir «" + nombreDe(u) + "»?")
                    .setMessage(razones.toString().trim())
                    .setPositiveButton("Abrir", (x, w) -> cargar(u, d, null))
                    .setNegativeButton("Cancelar", null)
                    .show();
        } else {
            cargar(u, d, null);
        }
    }

    /** Carga los bytes en el editor. Si forzar != null, usa esa codificación (índice de NOMBRES_CODIF). */
    private void cargar(Uri u, byte[] datos, Integer forzar) {
        int salto = 0;
        if (forzar != null) {
            fijarCodificacion(forzar);
            if (bomCoincide(datos, bom)) salto = bom.length;
        } else if (datos.length >= 3 && (datos[0] & 0xFF) == 0xEF && (datos[1] & 0xFF) == 0xBB && (datos[2] & 0xFF) == 0xBF) {
            charset = StandardCharsets.UTF_8; salto = 3;
        } else if (datos.length >= 2 && (datos[0] & 0xFF) == 0xFF && (datos[1] & 0xFF) == 0xFE) {
            charset = StandardCharsets.UTF_16LE; salto = 2;
        } else if (datos.length >= 2 && (datos[0] & 0xFF) == 0xFE && (datos[1] & 0xFF) == 0xFF) {
            charset = StandardCharsets.UTF_16BE; salto = 2;
        } else {
            int u16 = utf16SinBom(datos);
            if (u16 == 1) charset = StandardCharsets.UTF_16LE;
            else if (u16 == 2) charset = StandardCharsets.UTF_16BE;
            else charset = esUtf8Valido(datos) ? StandardCharsets.UTF_8 : Charset.forName("windows-1252");
        }
        if (forzar == null) {
            bom = new byte[salto];
            System.arraycopy(datos, 0, bom, 0, salto);
        }
        String texto = new String(datos, salto, datos.length - salto, charset);

        // Saltos de línea: Windows (\r\n), Linux/Android/macOS/iOS (\n) o Mac antiguo (\r)
        int crlf = 0, cr = 0, lf = 0;
        for (int i = 0; i < texto.length(); i++) {
            char c = texto.charAt(i);
            if (c == '\r') {
                if (i + 1 < texto.length() && texto.charAt(i + 1) == '\n') { crlf++; i++; } else cr++;
            } else if (c == '\n') lf++;
        }
        if (crlf > 0 && crlf >= lf && crlf >= cr) saltos = "\r\n";
        else if (cr > lf) saltos = "\r";
        else saltos = "\n";
        if (crlf + cr > 0) texto = texto.replace("\r\n", "\n").replace('\r', '\n');

        aplicando = true;
        editor.setText(texto);
        editor.setSelection(0);
        aplicando = false;

        uri = u;
        nombre = nombreDe(u);
        bytesOriginales = datos;
        soloLectura = true;
        aplicarModo();
        pilaDeshacer.clear();
        pilaRehacer.clear();
        modificado = false;
        if (barraBuscar.getVisibility() == View.VISIBLE) cerrarBusqueda();
        actualizarEstado();
        mostrarEditor();

        // Conservar permiso si se puede (solo funciona con el selector de Android)
        try {
            getContentResolver().takePersistableUriPermission(u,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (Exception ignorado) { }
    }

    private boolean bomCoincide(byte[] d, byte[] b) {
        if (b.length == 0 || d.length < b.length) return false;
        for (int i = 0; i < b.length; i++) if (d[i] != b[i]) return false;
        return true;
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

    /** UTF-16 sin BOM (algunos programas de Windows): 1 = LE, 2 = BE, 0 = no. */
    private int utf16SinBom(byte[] d) {
        int n = Math.min(d.length, 8192) & ~1;
        if (n < 4) return 0;
        int cerosPar = 0, cerosImpar = 0;
        for (int i = 0; i < n; i++) {
            if (d[i] == 0) { if ((i & 1) == 0) cerosPar++; else cerosImpar++; }
        }
        int mitad = n / 2;
        if (cerosImpar > mitad * 0.3 && cerosPar < mitad * 0.05) return 1;
        if (cerosPar > mitad * 0.3 && cerosImpar < mitad * 0.05) return 2;
        return 0;
    }

    private boolean pareceBinario(byte[] d) {
        if (d.length >= 2 && (((d[0] & 0xFF) == 0xFF && (d[1] & 0xFF) == 0xFE) || ((d[0] & 0xFF) == 0xFE && (d[1] & 0xFF) == 0xFF)))
            return false;
        if (utf16SinBom(d) != 0) return false;
        int n = Math.min(d.length, 8192);
        int raros = 0;
        for (int i = 0; i < n; i++) {
            int b = d[i] & 0xFF;
            if (b == 0) return true;
            if (b < 0x09 || (b > 0x0D && b < 0x20 && b != 0x1B)) raros++;
        }
        return n > 0 && raros > n / 10;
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
        soloLectura = false;
        aplicarModo();
        aplicando = true;
        editor.setText("");
        aplicando = false;
        uri = null;
        nombre = "Sin título";
        charset = StandardCharsets.UTF_8;
        bom = new byte[0];
        saltos = "\n";
        bytesOriginales = null;
        abiertoDesdeFuera = false;
        pilaDeshacer.clear();
        pilaRehacer.clear();
        modificado = false;
        actualizarTitulo();
        actualizarEstado();
        editor.requestFocus();
    }

    // =====================================================================
    // Codificación y saltos de línea
    // =====================================================================

    private int indiceCodificacion() {
        if (charset.equals(StandardCharsets.UTF_8)) return bom.length > 0 ? 1 : 0;
        if (charset.equals(StandardCharsets.UTF_16LE)) return 2;
        if (charset.equals(StandardCharsets.UTF_16BE)) return 3;
        return 4;
    }

    private void fijarCodificacion(int i) {
        switch (i) {
            case 0: charset = StandardCharsets.UTF_8; bom = new byte[0]; break;
            case 1: charset = StandardCharsets.UTF_8; bom = new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF}; break;
            case 2: charset = StandardCharsets.UTF_16LE; bom = new byte[]{(byte) 0xFF, (byte) 0xFE}; break;
            case 3: charset = StandardCharsets.UTF_16BE; bom = new byte[]{(byte) 0xFE, (byte) 0xFF}; break;
            default: charset = Charset.forName("windows-1252"); bom = new byte[0]; break;
        }
    }

    private int indiceSaltos() {
        for (int i = 0; i < VALORES_SALTOS.length; i++) if (VALORES_SALTOS[i].equals(saltos)) return i;
        return 1;
    }

    private void elegirCodificacion() {
        new AlertDialog.Builder(this)
                .setTitle("Codificación")
                .setSingleChoiceItems(NOMBRES_CODIF, indiceCodificacion(), (d, i) -> {
                    d.dismiss();
                    if (i == indiceCodificacion()) return;
                    if (bytesOriginales == null) {
                        fijarCodificacion(i); marcarModificado(); actualizarEstado();
                        return;
                    }
                    new AlertDialog.Builder(this)
                            .setTitle(NOMBRES_CODIF[i])
                            .setMessage("• Guardar con esta: el texto se queda igual y se guardará en " + NOMBRES_CODIF[i]
                                    + ".\n\n• Volver a leer: úsalo si ves letras raras (Ã±, Ã©, �). Relee el archivo original con esta codificación"
                                    + (modificado ? " y se pierden los cambios sin guardar." : "."))
                            .setPositiveButton("Guardar con esta", (x, w) -> {
                                fijarCodificacion(i); marcarModificado(); actualizarEstado();
                            })
                            .setNegativeButton("Volver a leer", (x, w) -> cargar(uri, bytesOriginales, i))
                            .setNeutralButton("Cancelar", null)
                            .show();
                })
                .show();
    }

    private void elegirSaltos() {
        new AlertDialog.Builder(this)
                .setTitle("Saltos de línea al guardar")
                .setSingleChoiceItems(NOMBRES_SALTOS, indiceSaltos(), (d, i) -> {
                    d.dismiss();
                    if (!VALORES_SALTOS[i].equals(saltos)) {
                        saltos = VALORES_SALTOS[i];
                        marcarModificado();
                        actualizarEstado();
                    }
                })
                .show();
    }

    /** Si hay caracteres que no caben en la codificación actual (p. ej. emojis en ANSI), ofrece cambiar a UTF-8. */
    private void revisarCodificacion(Runnable continuar) {
        if (charset.newEncoder().canEncode(editor.getText().toString())) { continuar.run(); return; }
        new AlertDialog.Builder(this)
                .setTitle("Caracteres no compatibles")
                .setMessage("El texto tiene caracteres que no existen en " + NOMBRES_CODIF[indiceCodificacion()]
                        + " y se perderían. ¿Guardar en UTF-8?")
                .setPositiveButton("Usar UTF-8", (d, w) -> { fijarCodificacion(0); actualizarEstado(); continuar.run(); })
                .setNegativeButton("Cancelar", (d, w) -> despuesDeGuardar = null)
                .setOnCancelListener(d -> despuesDeGuardar = null)
                .show();
    }

    // =====================================================================
    // Guardar
    // =====================================================================

    private void guardar() {
        revisarCodificacion(() -> {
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
        });
    }

    private void guardarComo() {
        String sugerido = uri == null ? "nota.txt" : nombre;
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType(mimePara(sugerido));
        i.putExtra(Intent.EXTRA_TITLE, sugerido);
        Uri inicial = carpetaActualUri();
        if (inicial != null) i.putExtra(DocumentsContract.EXTRA_INITIAL_URI, inicial);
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
        if (!saltos.equals("\n")) texto = texto.replace("\n", saltos);
        byte[] cuerpo = texto.getBytes(charset);
        String[] modos = {"wt", "w"};
        for (String modo : modos) {
            try (OutputStream out = getContentResolver().openOutputStream(destino, modo)) {
                if (out == null) continue;
                out.write(bom);
                out.write(cuerpo);
                out.flush();
                ByteArrayOutputStream copia = new ByteArrayOutputStream();
                copia.write(bom);
                copia.write(cuerpo);
                bytesOriginales = copia.toByteArray();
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
            abiertoDesdeFuera = false;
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
        } else if (req == REQ_CARPETA) {
            try {
                getContentResolver().takePersistableUriPermission(u,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            } catch (Exception e) {
                aviso("No se pudo obtener permiso para esa carpeta");
                return;
            }
            Set<String> set = new HashSet<>(prefs.getStringSet("carpetas", new HashSet<>()));
            set.add(u.toString());
            prefs.edit().putStringSet("carpetas", set).apply();
            abrirRaiz(u);
        }
    }

    // =====================================================================
    // Explorador
    // =====================================================================

    private boolean tienePermiso(Uri u) {
        for (UriPermission p : getContentResolver().getPersistedUriPermissions())
            if (p.getUri().equals(u) && p.isReadPermission()) return true;
        return false;
    }

    private List<Uri> carpetasGuardadas() {
        List<Uri> lista = new ArrayList<>();
        Set<String> set = new HashSet<>(prefs.getStringSet("carpetas", new HashSet<>()));
        boolean cambio = false;
        for (String s : new ArrayList<>(set)) {
            Uri u = Uri.parse(s);
            if (tienePermiso(u)) lista.add(u); else { set.remove(s); cambio = true; }
        }
        if (cambio) prefs.edit().putStringSet("carpetas", set).apply();
        Collections.sort(lista, (a, b) -> etiquetaRaiz(a).compareToIgnoreCase(etiquetaRaiz(b)));
        return lista;
    }

    /** "primary:Documents/notas" → "Documents/notas" */
    private String etiquetaRaiz(Uri arbol) {
        String id = DocumentsContract.getTreeDocumentId(arbol);
        int p = id.indexOf(':');
        String resto = p >= 0 ? id.substring(p + 1) : id;
        if (resto.isEmpty()) return id.startsWith("primary") ? "Almacenamiento interno" : "Tarjeta SD";
        return id.startsWith("primary") ? resto : "SD/" + resto;
    }

    private void pedirCarpeta(boolean documentos) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        if (documentos)
            i.putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri(PROVEEDOR, "primary:Documents"));
        try {
            startActivityForResult(i, REQ_CARPETA);
            if (documentos) aviso("Toca «Usar esta carpeta» y luego «Permitir»");
        } catch (Exception e) {
            aviso("No se encontró el selector de carpetas");
        }
    }

    private void abrirRaiz(Uri arbol) {
        raiz = arbol;
        prefs.edit().putString("carpeta_actual", arbol.toString()).apply();
        ruta.clear();
        ruta.add(new String[]{DocumentsContract.getTreeDocumentId(arbol), etiquetaRaiz(arbol)});
        if (!enExplorador) mostrarExplorador(); else cargarCarpeta();
    }

    private Uri carpetaActualUri() {
        if (raiz == null || ruta.isEmpty()) return null;
        return DocumentsContract.buildDocumentUriUsingTree(raiz, ruta.get(ruta.size() - 1)[0]);
    }

    private void sinAcceso() {
        items = new ArrayList<>();
        adaptador.notifyDataSetChanged();
        rutaTxt.setText("Sin carpeta");
        vacioTxt.setText("Android pide que elijas una vez la carpeta que Libreta puede ver.\n\nEmpieza con Documents; después puedes agregar más carpetas desde «Carpeta».");
        vacioTxt.setVisibility(View.VISIBLE);
        botonAcceso.setVisibility(View.VISIBLE);
    }

    private void cargarCarpeta() {
        if (raiz == null || ruta.isEmpty()) { sinAcceso(); return; }
        botonAcceso.setVisibility(View.GONE);
        StringBuilder sb = new StringBuilder("📂 ");
        for (int i = 0; i < ruta.size(); i++) { if (i > 0) sb.append(" / "); sb.append(ruta.get(i)[1]); }
        rutaTxt.setText(sb.toString() + "   ▾");

        final Uri arbol = raiz;
        final String docId = ruta.get(ruta.size() - 1)[0];
        final boolean todos = prefs.getBoolean("todos", false);
        final boolean hayArriba = ruta.size() > 1;
        final int gen = ++generacion;
        new Thread(() -> {
            List<Item> lista = new ArrayList<>();
            String error = null;
            Uri hijos = DocumentsContract.buildChildDocumentsUriUsingTree(arbol, docId);
            String[] cols = {DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED};
            try (Cursor c = getContentResolver().query(hijos, cols, null, null, null)) {
                while (c != null && c.moveToNext()) {
                    Item it = new Item();
                    it.id = c.getString(0);
                    it.nombre = c.getString(1);
                    it.mime = c.getString(2);
                    it.tam = c.isNull(3) ? 0 : c.getLong(3);
                    it.fecha = c.isNull(4) ? 0 : c.getLong(4);
                    it.carpeta = DocumentsContract.Document.MIME_TYPE_DIR.equals(it.mime);
                    if (it.nombre == null || it.nombre.startsWith(".")) continue;
                    if (!it.carpeta && !todos && !esTexto(it)) continue;
                    lista.add(it);
                }
            } catch (Exception e) {
                error = e.getMessage();
            }
            Collections.sort(lista, (a, b) -> {
                if (a.carpeta != b.carpeta) return a.carpeta ? -1 : 1;
                return a.nombre.compareToIgnoreCase(b.nombre);
            });
            if (hayArriba) {
                Item subir = new Item();
                subir.subir = true;
                subir.nombre = "..";
                lista.add(0, subir);
            }
            final String err = error;
            runOnUiThread(() -> {
                if (gen != generacion) return;
                items = lista;
                adaptador.notifyDataSetChanged();
                boolean vacio = lista.size() == (hayArriba ? 1 : 0);
                if (err != null) {
                    vacioTxt.setText("No se pudo leer la carpeta.\nQuizá se quitó el permiso: vuelve a elegirla desde «Carpeta».");
                    vacioTxt.setVisibility(View.VISIBLE);
                } else if (vacio) {
                    vacioTxt.setText(todos ? "Carpeta vacía" : "No hay archivos de texto aquí.\n(Menú → «Mostrar todos los archivos» para ver el resto)");
                    vacioTxt.setVisibility(View.VISIBLE);
                } else {
                    vacioTxt.setVisibility(View.GONE);
                }
            });
        }).start();
    }

    private boolean esTexto(Item it) {
        if (it.mime != null && it.mime.startsWith("text/")) return true;
        int p = it.nombre.lastIndexOf('.');
        return p >= 0 && EXT_TEXTO.contains(it.nombre.substring(p + 1).toLowerCase(Locale.ROOT));
    }

    private void tocarItem(Item it) {
        if (it.subir) { ruta.remove(ruta.size() - 1); cargarCarpeta(); return; }
        if (it.carpeta) { ruta.add(new String[]{it.id, it.nombre}); cargarCarpeta(); return; }
        final Uri doc = DocumentsContract.buildDocumentUriUsingTree(raiz, it.id);
        confirmarSiHayCambios(() -> { abiertoDesdeFuera = false; abrir(doc); });
    }

    private void selectorCarpetas() {
        final List<Uri> carpetas = carpetasGuardadas();
        final List<String> etiquetas = new ArrayList<>();
        final List<Runnable> acciones = new ArrayList<>();
        boolean hayDocuments = false;
        for (final Uri c : carpetas) {
            String e = etiquetaRaiz(c);
            if (e.equals("Documents")) hayDocuments = true;
            etiquetas.add((c.equals(raiz) ? "✓  " : "📁  ") + e);
            acciones.add(() -> abrirRaiz(c));
        }
        if (!hayDocuments) {
            etiquetas.add("📄  Dar acceso a Documents");
            acciones.add(() -> pedirCarpeta(true));
        }
        etiquetas.add("➕  Agregar otra carpeta…");
        acciones.add(() -> pedirCarpeta(false));
        if (raiz != null) {
            etiquetas.add("➖  Quitar «" + etiquetaRaiz(raiz) + "» de la lista");
            acciones.add(this::quitarCarpetaActual);
        }
        new AlertDialog.Builder(this)
                .setTitle("Carpetas")
                .setItems(etiquetas.toArray(new String[0]), (d, i) -> acciones.get(i).run())
                .show();
    }

    private void quitarCarpetaActual() {
        if (raiz == null) return;
        try {
            getContentResolver().releasePersistableUriPermission(raiz,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (Exception ignorado) { }
        Set<String> set = new HashSet<>(prefs.getStringSet("carpetas", new HashSet<>()));
        set.remove(raiz.toString());
        prefs.edit().putStringSet("carpetas", set).remove("carpeta_actual").apply();
        raiz = null;
        ruta.clear();
        List<Uri> quedan = carpetasGuardadas();
        if (!quedan.isEmpty()) abrirRaiz(quedan.get(0)); else sinAcceso();
    }

    private void nuevoArchivoAqui() {
        final Uri carpeta = carpetaActualUri();
        if (carpeta == null) { aviso("Primero elige una carpeta"); return; }
        final EditText campo = new EditText(this);
        campo.setSingleLine(true);
        campo.setText("nota.txt");
        campo.setSelection(0, 4);
        new AlertDialog.Builder(this)
                .setTitle("Nuevo archivo")
                .setView(campo)
                .setPositiveButton("Crear", (d, w) -> {
                    String n = campo.getText().toString().trim();
                    if (n.isEmpty()) return;
                    if (!n.contains(".")) n += ".txt";
                    final String nom = n;
                    confirmarSiHayCambios(() -> {
                        try {
                            Uri nuevoDoc = DocumentsContract.createDocument(getContentResolver(), carpeta, mimePara(nom), nom);
                            if (nuevoDoc == null) throw new Exception("sin respuesta");
                            nuevo();
                            uri = nuevoDoc;
                            nombre = nombreDe(nuevoDoc);
                            actualizarTitulo();
                            mostrarEditor();
                        } catch (Exception e) {
                            aviso("No se pudo crear: " + e.getMessage());
                        }
                    });
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    private String tamTexto(long b) {
        if (b < 1024) return b + " B";
        if (b < 1048576) return String.format(Locale.US, "%.1f KB", b / 1024f);
        return String.format(Locale.US, "%.1f MB", b / 1048576f);
    }

    private class Adaptador extends BaseAdapter {
        public int getCount() { return items.size(); }
        public Object getItem(int p) { return items.get(p); }
        public long getItemId(int p) { return p; }

        public View getView(int p, View v, ViewGroup padre) {
            TextView icono, titulo, detalle;
            if (v == null) {
                LinearLayout fila = new LinearLayout(MainActivity.this);
                fila.setOrientation(LinearLayout.HORIZONTAL);
                fila.setGravity(Gravity.CENTER_VERTICAL);
                fila.setPadding(dp(12), dp(10), dp(12), dp(10));
                icono = new TextView(MainActivity.this);
                icono.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
                icono.setPadding(0, 0, dp(12), 0);
                fila.addView(icono);
                LinearLayout textos = new LinearLayout(MainActivity.this);
                textos.setOrientation(LinearLayout.VERTICAL);
                titulo = new TextView(MainActivity.this);
                titulo.setTextColor(0xFFE6E6E6);
                titulo.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
                detalle = new TextView(MainActivity.this);
                detalle.setTextColor(0xFF78909C);
                detalle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                textos.addView(titulo);
                textos.addView(detalle);
                fila.addView(textos, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
                fila.setTag(new TextView[]{icono, titulo, detalle});
                v = fila;
            }
            TextView[] t = (TextView[]) v.getTag();
            Item it = items.get(p);
            if (it.subir) {
                t[0].setText("⬆");
                t[1].setText("Subir");
                t[2].setVisibility(View.GONE);
            } else {
                t[0].setText(it.carpeta ? "📁" : "📄");
                t[1].setText(it.nombre);
                String det = it.fecha > 0
                        ? DateFormat.format("dd/MM/yyyy HH:mm", it.fecha).toString() : "";
                if (!it.carpeta) det = tamTexto(it.tam) + (det.isEmpty() ? "" : "  ·  " + det);
                t[2].setText(det);
                t[2].setVisibility(det.isEmpty() ? View.GONE : View.VISIBLE);
            }
            return v;
        }
    }

    // =====================================================================
    // Deshacer / rehacer
    // =====================================================================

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

    private void aplicarModo() {
        editor.setShowSoftInputOnFocus(!soloLectura);
        editor.setCursorVisible(!soloLectura);
        if (soloLectura) ocultarTeclado();
        actualizarTitulo();
        invalidateOptionsMenu();
    }

    private void cambiarModo() {
        soloLectura = !soloLectura;
        aplicarModo();
        if (soloLectura) {
            aviso("Solo lectura");
        } else {
            editor.requestFocus();
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT);
            aviso("Modo edición");
        }
    }

    private void copiarTodo() {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm == null) return;
        cm.setPrimaryClip(ClipData.newPlainText(nombre, editor.getText().toString()));
        if (android.os.Build.VERSION.SDK_INT < 33) aviso("Texto copiado");   // Android 13+ ya muestra su aviso
    }

    private void deshacer() {
        if (soloLectura) { aviso("Toca ✏️ para editar"); return; }
        Cambio c = pilaDeshacer.pollLast();
        if (c == null) { aviso("Nada que deshacer"); return; }
        reemplazar(c.inicio, c.despues.length(), c.antes);
        pilaRehacer.addLast(c);
    }

    private void rehacer() {
        if (soloLectura) { aviso("Toca ✏️ para editar"); return; }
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

    // =====================================================================
    // Buscar
    // =====================================================================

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
        if (soloLectura) ocultarTeclado();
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
