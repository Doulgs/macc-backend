package com.andromeda.almach.purchasing;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record SupplierInput(@Size(max = 160) String name, @Size(max = 160) String tradeName,
                            @Pattern(regexp = "CPF|CNPJ|^$") String documentType, @Size(max = 32) String documentNumber,
                            @Size(max = 32) String stateRegistration, @Email @Size(max = 254) String email,
                            @Size(max = 40) String phone, @Size(max = 16) String zipCode, @Size(max = 160) String street,
                            @Size(max = 20) String number, @Size(max = 80) String complement,
                            @Size(max = 80) String neighborhood, @Size(max = 80) String city, @Size(max = 2) String state,
                            @Size(max = 2000) String notes, @Pattern(regexp = "ACTIVE|ARCHIVED") String status) {
}
