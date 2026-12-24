package com.eval.gameeval.models.DTO.Project;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.deser.std.StdScalarDeserializer;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

import java.io.IOException;
import java.util.List;

public record PeerRosterRequest(
        @NotNull @Pattern(regexp = "0|[1-9][0-9]{0,18}") @DecimalMax("9223372036854775807")
        @JsonDeserialize(using = StrictString.class) String revision,
        @Schema(description = "读取时完整的候选作品组 ID，拒绝过期分组")
        @JsonDeserialize(contentUsing = StrictString.class)
        @NotEmpty List<@NotNull @Pattern(regexp = "[1-9][0-9]{0,18}") @DecimalMax("9223372036854775807") String> groupIds,
        @NotEmpty List<@NotNull @Valid PeerRosterAssignment> members) {

    public record PeerRosterAssignment(
            @NotNull @Pattern(regexp = "[1-9][0-9]{0,18}") @DecimalMax("9223372036854775807")
            @JsonDeserialize(using = StrictString.class) String userId,
            @Schema(nullable = true, description = "仅评审时为空，其他成员必须指定本项目小组")
            @Pattern(regexp = "[1-9][0-9]{0,18}") @DecimalMax("9223372036854775807")
            @JsonDeserialize(using = StrictString.class) String groupId,
            @Schema(defaultValue = "false")
            @JsonDeserialize(using = StrictBoolean.class) boolean reviewOnly) {}

    // 禁止 Jackson 将 JSON 数值自动转为字符串，或将字符串、数字解释成“仅评审”。
    public static final class StrictString extends StdScalarDeserializer<String> {
        public StrictString() {
            super(String.class);
        }

        @Override
        public String deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (!parser.hasToken(JsonToken.VALUE_STRING)) {
                return (String) context.handleUnexpectedToken(String.class, parser);
            }
            return parser.getText();
        }
    }

    public static final class StrictBoolean extends StdScalarDeserializer<Boolean> {
        public StrictBoolean() {
            super(Boolean.class);
        }

        @Override
        public Boolean deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (!parser.hasToken(JsonToken.VALUE_TRUE) && !parser.hasToken(JsonToken.VALUE_FALSE)) {
                return (Boolean) context.handleUnexpectedToken(Boolean.class, parser);
            }
            return parser.getBooleanValue();
        }

        @Override
        public Boolean getNullValue(DeserializationContext context) {
            return false;
        }
    }
}
