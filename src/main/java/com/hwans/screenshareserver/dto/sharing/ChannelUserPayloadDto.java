package com.hwans.screenshareserver.dto.sharing;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.annotations.ApiModel;
import io.swagger.annotations.ApiModelProperty;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.experimental.SuperBuilder;

@Getter
@SuperBuilder
@NoArgsConstructor
@ApiModel(description = "dto for websocket join channel")
public class ChannelUserPayloadDto extends PayloadDto {
    /**
     * The user left deliberately, as opposed to a dropped connection that may come back.
     */
    public static final String REASON_LEFT = "LEFT";

    @ApiModelProperty(value = "user", required = true)
    ChannelUserDto user;
    @ApiModelProperty(value = "why the user parted: \"LEFT\" if on purpose, absent if the connection was lost")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    String reason;
}
