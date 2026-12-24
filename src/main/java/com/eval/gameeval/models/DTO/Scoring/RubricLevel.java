package com.eval.gameeval.models.DTO.Scoring;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.deser.std.StdScalarDeserializer;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.experimental.Accessors;

import java.io.IOException;
import java.io.Serial;
import java.io.Serializable;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Accessors(chain = true)
public class RubricLevel implements Serializable {
    @Serial
    private static final long serialVersionUID = 1L;

    @Schema(minLength = 1, maxLength = 30)
    private String label;

    @Schema(description = "档位整数下界，含该分")
    @JsonDeserialize(using = IntegerScoreDeserializer.class)
    private Integer minScore;

    @Schema(description = "档位整数上界，小数在下一档下界前归本档，末档含满分")
    @JsonDeserialize(using = IntegerScoreDeserializer.class)
    private Integer maxScore;

    @Schema(minLength = 1, maxLength = 200)
    private String description;

    public static final class IntegerScoreDeserializer extends StdScalarDeserializer<Integer> {
        public IntegerScoreDeserializer() {
            super(Integer.class);
        }

        @Override
        public Integer deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
                return (Integer) context.handleUnexpectedToken(Integer.class, parser);
            }
            return parser.getIntValue();
        }
    }
}
