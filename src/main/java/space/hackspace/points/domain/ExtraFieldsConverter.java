package space.hackspace.points.domain;

import java.util.ArrayList;
import java.util.List;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;

/** Extra field definitions ⇄ JSON text in a plain varchar column. */
@Converter
public class ExtraFieldsConverter implements AttributeConverter<List<ExtraField>, String> {

    @Override
    public String convertToDatabaseColumn(List<ExtraField> fields) {
        try {
            return JsonMapConverter.JSON.writeValueAsString(fields == null ? List.of() : fields);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException(e);
        }
    }

    @Override
    public List<ExtraField> convertToEntityAttribute(String text) {
        if (text == null || text.isBlank()) {
            return new ArrayList<>();
        }
        try {
            return JsonMapConverter.JSON.readValue(text, new TypeReference<List<ExtraField>>() { });
        } catch (JsonProcessingException e) {
            return new ArrayList<>();
        }
    }
}
