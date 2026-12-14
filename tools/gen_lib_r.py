#!/usr/bin/env python3
"""
Gera o R.java de uma biblioteca AAR para o pipeline manual
(aapt2 + javac + d8, sem Gradle).

Uso: gen_lib_r.py <symbols.txt do link> <R.txt do AAR> <pacote> <saida R.java>

- IDs simples (int tipo nome): pega o valor FINAL do symbols.txt.
- int[] styleable: pega o array FINAL do symbols.txt.
- int styleable Nome_atributo: indice posicional do R.txt do AAR.
"""
import re
import sys

def parse_symbols(path):
    simple = {}
    arrays = {}
    for line in open(path, encoding="utf-8"):
        line = line.strip()
        m = re.match(r"int\[\] styleable (\S+) \{ (.*) \}", line)
        if m:
            arrays[m.group(1)] = [v.strip() for v in m.group(2).split(",")]
            continue
        m = re.match(r"int (\S+) (\S+) (0x[0-9a-fA-F]+)$", line)
        if m:
            simple[(m.group(1), m.group(2))] = m.group(3)
    return simple, arrays

def main():
    symbols_path, rtxt_path, package, out_path = sys.argv[1:5]
    simple, arrays = parse_symbols(symbols_path)

    classes = {}
    order = []
    for line in open(rtxt_path, encoding="utf-8"):
        line = line.strip()
        m = re.match(r"int\[\] styleable (\S+) \{ .* \}", line)
        if m:
            name = m.group(1)
            vals = arrays.get(name)
            if vals is None:
                continue
            if "styleable" not in classes:
                classes["styleable"] = []
                order.append("styleable")
            classes["styleable"].append(
                "public static final int[] %s = new int[] { %s };" % (name, ", ".join(vals)))
            continue
        m = re.match(r"int styleable (\S+) (\d+)$", line)
        if m:
            if "styleable" not in classes:
                classes["styleable"] = []
                order.append("styleable")
            classes["styleable"].append(
                "public static final int %s = %s;" % (m.group(1), m.group(2)))
            continue
        m = re.match(r"int (\S+) (\S+) 0x[0-9a-fA-F]+$", line)
        if m:
            typ, name = m.group(1), m.group(2)
            val = simple.get((typ, name))
            if val is None:
                continue
            if typ not in classes:
                classes[typ] = []
                order.append(typ)
            classes[typ].append("public static final int %s = %s;" % (name, val))

    out = ["package %s;" % package, "", "public final class R {"]
    for typ in order:
        out.append("  public static final class %s {" % typ)
        for ln in classes[typ]:
            out.append("    " + ln)
        out.append("  }")
    out.append("}")
    with open(out_path, "w", encoding="utf-8") as f:
        f.write("\n".join(out) + "\n")
    print("R gerado: %s (%d classes)" % (out_path, len(order)))

if __name__ == "__main__":
    main()
