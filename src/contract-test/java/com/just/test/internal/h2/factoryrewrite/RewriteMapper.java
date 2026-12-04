package com.just.test.internal.h2.factoryrewrite;

import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface RewriteMapper {

    @Select("SELECT IF(id = 1, DATE_FORMAT(created_at, '%Y-%m-%d'), 'no') "
            + "FROM rewrite_record WHERE id = #{id}")
    String rewritten(@Param("id") long id);
}
