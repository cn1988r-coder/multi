package com.multitv.player.data;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Parser JSON mínimo em streaming (Java puro, testável em JVM) para as
 * respostas do Xtream, que são arrays de objetos planos:
 *   [ {"stream_id": 1, "name": "Globo HD", ...}, ... ]
 *
 * Lê do InputStream sob demanda, sem montar a resposta inteira (nem a
 * árvore de objetos) na memória — essencial para catálogos com dezenas
 * de milhares de itens. Valores aninhados (objeto/array dentro de um
 * campo) são pulados e viram "". Números e booleanos voltam como texto
 * literal; null vira "".
 */
public final class JsonPull {

    private final BufferedReader in;
    private int pushed = -2; // -2 = nada guardado

    public JsonPull(InputStream input) {
        this.in = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8), 16384);
    }

    private int read() throws IOException {
        if (pushed != -2) {
            int c = pushed;
            pushed = -2;
            return c;
        }
        return in.read();
    }

    private int peek() throws IOException {
        if (pushed == -2) pushed = in.read();
        return pushed;
    }

    private void skipWs() throws IOException {
        int c;
        while ((c = peek()) == ' ' || c == '\t' || c == '\n' || c == '\r') {
            read();
        }
    }

    private int nextNonWs() throws IOException {
        skipWs();
        return read();
    }

    private void expect(int want) throws IOException {
        int c = nextNonWs();
        if (c != want) {
            throw new IOException("JSON inválido: esperado '" + (char) want
                + "', veio " + (c < 0 ? "EOF" : "'" + (char) c + "'"));
        }
    }

    /** Consome o '[' inicial do array. */
    public void beginArray() throws IOException {
        expect('[');
    }

    /**
     * true se há outro objeto no array. Consome a vírgula separadora.
     * Deve ser chamado depois de beginArray() e depois de cada nextObject().
     *
     * TOLERANTE (painéis variam): qualquer valor SOLTO no array que não
     * seja um objeto — número, string, null, array aninhado — é PULADO
     * em silêncio, nunca derruba a lista inteira.
     */
    public boolean hasNext() throws IOException {
        while (true) {
            skipWs();
            int c = peek();
            if (c == ']') {
                read();
                return false;
            }
            if (c == ',') {
                read();
                continue;
            }
            if (c == '{') return true;
            if (c == -1) {
                throw new IOException("JSON inválido: EOF dentro do array");
            }
            // Valor solto inesperado: pula e tenta o próximo elemento.
            readValue();
        }
    }

    /** Lê um objeto plano { "k": v, ... } como mapa campo -> texto. */
    public Map<String, String> nextObject() throws IOException {
        expect('{');
        Map<String, String> out = new LinkedHashMap<>();
        skipWs();
        if (peek() == '}') {
            read();
            return out;
        }
        while (true) {
            String key = readString();
            expect(':');
            out.put(key, readValue());
            skipWs();
            int c = read();
            if (c == '}') return out;
            if (c != ',') {
                throw new IOException("JSON inválido: esperado ',' ou '}' no objeto");
            }
        }
    }

    private String readValue() throws IOException {
        skipWs();
        int c = peek();
        if (c == '"') return readString();
        if (c == '{' || c == '[') {
            skipComposite();
            return "";
        }
        // número / true / false / null: lê o token literal
        StringBuilder sb = new StringBuilder();
        while (true) {
            int ch = peek();
            if (ch == -1 || ch == ',' || ch == '}' || ch == ']'
                    || ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r') {
                break;
            }
            sb.append((char) read());
        }
        String tok = sb.toString();
        return "null".equals(tok) ? "" : tok;
    }

    /** Pula um valor composto (objeto ou array), respeitando strings. */
    private void skipComposite() throws IOException {
        int depth = 0;
        while (true) {
            int c = read();
            if (c == -1) throw new IOException("JSON inválido: EOF dentro de valor composto");
            if (c == '"') {
                // pula a string inteira
                while (true) {
                    int s = read();
                    if (s == -1) throw new IOException("JSON inválido: EOF dentro de string");
                    if (s == '\\') {
                        read();
                    } else if (s == '"') {
                        break;
                    }
                }
            } else if (c == '{' || c == '[') {
                depth++;
            } else if (c == '}' || c == ']') {
                depth--;
                if (depth == 0) return;
            }
        }
    }

    private String readString() throws IOException {
        expect('"');
        StringBuilder sb = new StringBuilder();
        while (true) {
            int c = in.read();
            if (c == -1) throw new IOException("JSON inválido: EOF dentro de string");
            if (c == '"') return sb.toString();
            if (c == '\\') {
                int e = in.read();
                switch (e) {
                    case '"': sb.append('"'); break;
                    case '\\': sb.append('\\'); break;
                    case '/': sb.append('/'); break;
                    case 'b': sb.append('\b'); break;
                    case 'f': sb.append('\f'); break;
                    case 'n': sb.append('\n'); break;
                    case 'r': sb.append('\r'); break;
                    case 't': sb.append('\t'); break;
                    case 'u': {
                        int v = 0;
                        for (int i = 0; i < 4; i++) {
                            int h = in.read();
                            int d = Character.digit((char) h, 16);
                            if (d < 0) throw new IOException("JSON inválido: escape \\u");
                            v = (v << 4) | d;
                        }
                        sb.append((char) v);
                        break;
                    }
                    default:
                        throw new IOException("JSON inválido: escape desconhecido");
                }
            } else {
                sb.append((char) c);
            }
        }
    }

    public void close() {
        try { in.close(); } catch (IOException ignored) { }
    }
}
