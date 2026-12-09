package space.hackspace.points.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

class ExtraFieldTest {

    @Test
    void parsesTheEditorSpecAndRoundTrips() {
        List<ExtraField> f = ExtraField.parse("""
                Use by: date required due

                Litres: number
                Brand: choice(Tesco | Lidl|Other), required
                Notes: text optional""");
        assertThat(f).hasSize(4);
        assertThat(f.get(0)).isEqualTo(new ExtraField("use-by", "Use by", ExtraField.Type.DATE, true, List.of(), true));
        assertThat(f.get(2).choices()).containsExactly("Tesco", "Lidl", "Other");
        assertThat(f.get(2).required()).isTrue();
        assertThat(f.get(3).required()).isFalse();
        assertThat(ExtraField.parse(ExtraField.toSpec(f))).isEqualTo(f);
        assertThat(ExtraField.parse("  ")).isEmpty();
    }

    @Test
    void rejectsNonsenseWithFriendlyMessages() {
        assertThatThrownBy(() -> ExtraField.parse("no colon")).hasMessageContaining("Label: type");
        assertThatThrownBy(() -> ExtraField.parse("X: colour")).hasMessageContaining("type must be");
        assertThatThrownBy(() -> ExtraField.parse("X: text due")).hasMessageContaining("only a date");
        assertThatThrownBy(() -> ExtraField.parse("A: date due\nB: date due")).hasMessageContaining("Only one");
        assertThatThrownBy(() -> ExtraField.parse("X: choice(a)")).hasMessageContaining("at least two");
        assertThatThrownBy(() -> ExtraField.parse("X: text\nx: number")).hasMessageContaining("Two fields");
        assertThatThrownBy(() -> ExtraField.parse("X: text sometimes")).hasMessageContaining("unknown option");
        String many = String.join("|", java.util.Collections.nCopies(20, "x".repeat(39)).stream()
                .map(c -> c + Math.random()).map(c -> c.substring(0, 40)).toList());
        StringBuilder spec = new StringBuilder();
        for (int i = 0; i < 8; i++) {
            spec.append("F").append(i).append(": choice(").append(many).append(")\n");
        }
        assertThatThrownBy(() -> ExtraField.parse(spec.toString())).hasMessageContaining("too long in total");
    }

    @Test
    void normalisesValues() {
        ExtraField date = new ExtraField(null, "Use by", ExtraField.Type.DATE, true, null, false);
        assertThat(date.normalise(" 2026-12-12 ")).isEqualTo("2026-12-12");
        assertThatThrownBy(() -> date.normalise("")).hasMessage("Use by is required");
        assertThatThrownBy(() -> date.normalise("12/12/26")).hasMessageContaining("date");
        ExtraField num = new ExtraField(null, "Litres", ExtraField.Type.NUMBER, false, null, false);
        assertThat(num.normalise("1,50")).isEqualTo("1.5");
        assertThat(num.normalise("")).isNull();
        assertThatThrownBy(() -> num.normalise("lots")).hasMessageContaining("number");
        ExtraField choice = new ExtraField(null, "Brand", ExtraField.Type.CHOICE, false, List.of("Tesco", "Lidl"), false);
        assertThat(choice.normalise("lidl")).isEqualTo("Lidl");
        assertThatThrownBy(() -> choice.normalise("Aldi")).hasMessageContaining("one of Tesco, Lidl");
        ExtraField text = new ExtraField(null, "Notes", ExtraField.Type.TEXT, false, null, false);
        assertThatThrownBy(() -> text.normalise("x".repeat(201))).hasMessageContaining("too long");
    }
}
