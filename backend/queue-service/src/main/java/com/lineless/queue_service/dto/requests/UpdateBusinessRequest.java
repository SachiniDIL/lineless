package com.lineless.queue_service.dto.requests;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class UpdateBusinessRequest {

    @NotBlank
    @Size(max = 255)
    private String name;

    private String description;

    @Size(max = 100)
    private String category;

    private String address;

    @Size(max = 50)
    private String phone;

    @Size(max = 50)
    private String timezone;

    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    private boolean isPublic = true;

    public boolean getIsPublic() {
        return isPublic;
    }

    public void setIsPublic(boolean isPublic) {
        this.isPublic = isPublic;
    }
}
