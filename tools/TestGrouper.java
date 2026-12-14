import com.multitv.player.data.Models;
import com.multitv.player.data.QualityGrouper;

import java.util.ArrayList;
import java.util.List;

/** Harness JVM do agrupador multi-rate (sem Android). */
public class TestGrouper {

    static int passed = 0, failed = 0;

    static void check(String label, Object actual, Object expected) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        if (ok) { passed++; System.out.println("OK   " + label); }
        else {
            failed++;
            System.out.println("FAIL " + label + " -> esperado [" + expected + "] veio [" + actual + "]");
        }
    }

    static Models.LiveChannel ch(int id, String name) {
        return new Models.LiveChannel(id, name, "", "1", "");
    }

    public static void main(String[] args) {
        // --- parse de sufixos ---
        check("Globo HD base", QualityGrouper.parse("Globo HD").base, "Globo");
        check("Globo HD qualidade", QualityGrouper.parse("Globo HD").quality, "HD");
        check("Globo FHD", QualityGrouper.parse("Globo FHD").quality, "FHD");
        check("Globo SD", QualityGrouper.parse("Globo SD").quality, "SD");
        check("Globo 4K", QualityGrouper.parse("Globo 4K").quality, "4K");
        check("Globo UHD base", QualityGrouper.parse("Globo UHD").base, "Globo");
        check("pipe | FHD", QualityGrouper.parse("SBT | FHD").base, "SBT");
        check("colchete [HD]", QualityGrouper.parse("Record [HD]").base, "Record");
        check("parentese (SD)", QualityGrouper.parse("Band (SD)").base, "Band");
        check("traco - HD", QualityGrouper.parse("ESPN - HD").base, "ESPN");
        check("minusculo hd", QualityGrouper.parse("globo hd").quality, "HD");
        check("sem sufixo base", QualityGrouper.parse("Globo RPC Maringá").base, "Globo RPC Maringá");
        check("sem sufixo qualidade", QualityGrouper.parse("Globo RPC Maringá").quality, null);
        check("HD no meio nao conta", QualityGrouper.parse("HD Filmes").quality, null);
        check("nome com HD final legitimo", QualityGrouper.parse("Canal HD").base, "Canal");
        check("espacos extras", QualityGrouper.parse("  Globo   HD  ").base, "Globo");
        check("colado EsporteHD", QualityGrouper.parse("EsporteHD").base, "Esporte");
        check("colado EsporteHD q", QualityGrouper.parse("EsporteHD").quality, "HD");

        // --- agrupamento ---
        List<Models.LiveChannel> list = new ArrayList<>();
        list.add(ch(1, "Globo HD"));
        list.add(ch(2, "Globo SD"));
        list.add(ch(3, "Globo FHD"));
        list.add(ch(4, "SBT HD"));
        list.add(ch(5, "SBT SD"));
        list.add(ch(6, "Record"));
        list.add(ch(7, "Globo 4K"));
        List<Models.ChannelGroup> groups = QualityGrouper.group(list);
        check("numero de grupos", groups.size(), 3);
        check("grupo Globo variantes", groups.get(0).variants.size(), 4);
        check("grupo Globo base", groups.get(0).baseName, "Globo");
        check("grupo Globo padrao = HD (id 1)", groups.get(0).defaultChannel().streamId, 1);
        check("grupo SBT variantes", groups.get(1).variants.size(), 2);
        check("grupo SBT padrao = HD (id 4)", groups.get(1).defaultChannel().streamId, 4);
        check("grupo Record variantes", groups.get(2).variants.size(), 1);
        check("grupo Record nao multirate", groups.get(2).isMultiRate(), false);
        check("grupo Globo multirate", groups.get(0).isMultiRate(), true);

        // Só SD + FHD: padrão deve ser FHD (melhor <= FHD)
        List<Models.LiveChannel> l2 = new ArrayList<>();
        l2.add(ch(10, "Canal SD"));
        l2.add(ch(11, "Canal FHD"));
        List<Models.ChannelGroup> g2 = QualityGrouper.group(l2);
        check("SD+FHD padrao = FHD", g2.get(0).defaultChannel().streamId, 11);

        // Só 4K: padrão é o 4K
        List<Models.LiveChannel> l3 = new ArrayList<>();
        l3.add(ch(20, "Cine 4K"));
        List<Models.ChannelGroup> g3 = QualityGrouper.group(l3);
        check("so 4K padrao = ele mesmo", g3.get(0).defaultChannel().streamId, 20);

        // Ordem de aparição preservada
        List<Models.LiveChannel> l4 = new ArrayList<>();
        l4.add(ch(30, "B HD"));
        l4.add(ch(31, "A HD"));
        l4.add(ch(32, "B SD"));
        List<Models.ChannelGroup> g4 = QualityGrouper.group(l4);
        check("ordem grupos B depois A", g4.get(0).baseName + "," + g4.get(1).baseName, "B,A");
        check("B juntou variantes", g4.get(0).variants.size(), 2);

        System.out.println();
        System.out.println("PASSOU: " + passed + "  FALHOU: " + failed);
        if (failed > 0) System.exit(1);
    }
}
