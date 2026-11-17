package com.icbc.val.api.lineage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/** 映射成员响应；与内网 camelCase 接口契约保持一致。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LineageMappingMemberDTO(
        Boolean defined,
        @com.fasterxml.jackson.annotation.JsonAlias("defined_lines") List<String> definedLines,
        @com.fasterxml.jackson.annotation.JsonAlias("field_count") Long fieldCount,
        String id,
        @com.fasterxml.jackson.annotation.JsonAlias("qualified_name") String qualifiedName,
        @com.fasterxml.jackson.annotation.JsonAlias("referenced_lines") List<String> referencedLines
) { }
