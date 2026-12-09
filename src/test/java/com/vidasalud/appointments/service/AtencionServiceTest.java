package com.vidasalud.appointments.service;

import com.vidasalud.appointments.Fixtures;
import com.vidasalud.appointments.catalogo.CuposCatalogo;
import com.vidasalud.appointments.messaging.CitaEventPublisher;
import com.vidasalud.appointments.model.Appointment;
import com.vidasalud.appointments.model.CambioEstado;
import com.vidasalud.appointments.model.EstadoAtencion;
import com.vidasalud.appointments.repository.AppointmentRepository;
import com.vidasalud.appointments.repository.CambioEstadoRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Mockito, AssertJ, MockMvc y los repositorios de Spring Data no declaran nulabilidad: se silencia ese aviso del IDE. */
@SuppressWarnings("null")
class AtencionServiceTest {

    private static final String TOKEN = "Bearer test-token";

    private final AppointmentRepository repo = mock(AppointmentRepository.class);
    private final CambioEstadoRepository historial = mock(CambioEstadoRepository.class);
    private final AgendaService agenda = mock(AgendaService.class);
    private final CitaEventPublisher eventos = mock(CitaEventPublisher.class);
    private final CuposCatalogo cupos = mock(CuposCatalogo.class);
    private AtencionService servicio;

    @BeforeEach
    void preparar() {
        servicio = new AtencionService(repo, historial, agenda, eventos, cupos, Fixtures.RELOJ);
        var guardar = (org.mockito.stubbing.Answer<Appointment>) inv -> {
            Appointment a = inv.getArgument(0);
            if (a.getId() == null) a.setId(10L);
            return a;
        };
        when(repo.save(any(Appointment.class))).thenAnswer(guardar);
        when(repo.saveAndFlush(any(Appointment.class))).thenAnswer(guardar);
    }

    @Test
    void creaLaSolicitudConHistorialYEvento() {
        when(agenda.motivoNoDisponible(any(), any())).thenReturn(Optional.empty());

        Appointment creada = servicio.crear(nueva(), AtencionService.RESPONSABLE_PACIENTE, TOKEN);

        assertThat(creada.getEstado()).isEqualTo(EstadoAtencion.SOLICITADA);
        verify(cupos).reservar(nueva().getServicioId(), TOKEN);
        assertThat(creada.getActualizadaEn()).isEqualTo(Fixtures.RELOJ.instant());
        ArgumentCaptor<CambioEstado> registro = ArgumentCaptor.forClass(CambioEstado.class);
        verify(historial).save(registro.capture());
        assertThat(registro.getValue().getResponsable()).isEqualTo("Paciente");
        verify(eventos).publicarCambio(org.mockito.ArgumentMatchers.eq(creada), org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void rechazaUnaHoraQueYaNoEstaDisponible() {
        when(agenda.motivoNoDisponible(any(), any())).thenReturn(Optional.of(AgendaService.MOTIVO_RESERVADA));

        assertThatThrownBy(() -> servicio.crear(nueva(), "Paciente", TOKEN))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("409");
        verify(repo, never()).save(any());
        verify(cupos, never()).reservar(any(), any());
    }

    @Test
    void sinCuposNoSeGuardaLaSolicitud() {
        when(agenda.motivoNoDisponible(any(), any())).thenReturn(Optional.empty());
        org.mockito.Mockito.doThrow(new ResponseStatusException(HttpStatus.CONFLICT, "sin cupos"))
                .when(cupos).reservar(any(), any());

        assertThatThrownBy(() -> servicio.crear(nueva(), "Paciente", TOKEN))
                .hasMessageContaining("409");
        verify(repo, never()).saveAndFlush(any());
    }

    @Test
    void siFallaElGuardadoDevuelveElCupo() {
        when(agenda.motivoNoDisponible(any(), any())).thenReturn(Optional.empty());
        when(repo.saveAndFlush(any(Appointment.class))).thenThrow(new RuntimeException("bd caída"));

        assertThatThrownBy(() -> servicio.crear(nueva(), "Paciente", TOKEN))
                .hasMessageContaining("bd caída");
        verify(cupos).liberar(nueva().getServicioId(), TOKEN);
    }

    @Test
    void lasReservasSimuladasNoConsumenCupos() {
        when(agenda.motivoNoDisponible(any(), any())).thenReturn(Optional.empty());
        Appointment simulada = nueva();
        simulada.setSimulada(true);

        servicio.crear(simulada, "Demanda simulada", null);

        verify(cupos, never()).reservar(any(), any());
    }

    @Test
    void unPacienteSoloPuedeCancelarSusCitas() {
        Appointment propia = nueva();
        propia.setId(5L);
        propia.setPacienteId("oid-ana");
        propia.setEstado(EstadoAtencion.CONFIRMADA);
        when(repo.findById(5L)).thenReturn(Optional.of(propia));

        assertThatThrownBy(() -> servicio.cambiarEstado(5L, EstadoAtencion.EN_ESPERA, "oid-ana", "Paciente", "x", TOKEN))
                .hasMessageContaining("403");
        assertThatThrownBy(() -> servicio.cambiarEstado(5L, EstadoAtencion.CANCELADA, "oid-otro", "Paciente", "x", TOKEN))
                .hasMessageContaining("404");

        Appointment cancelada = servicio.cambiarEstado(5L, EstadoAtencion.CANCELADA, "oid-ana", "Paciente", "Cancelada", TOKEN);
        assertThat(cancelada.getEstado()).isEqualTo(EstadoAtencion.CANCELADA);
        assertThat(cancelada.getObservacion()).isEqualTo("Cancelada");
        verify(cupos).liberar(propia.getServicioId(), TOKEN);
    }

    @Test
    void alCancelarNoSeDevuelveCupoSiLaCitaEraSimulada() {
        Appointment simulada = nueva();
        simulada.setId(6L);
        simulada.setEstado(EstadoAtencion.SOLICITADA);
        simulada.setSimulada(true);
        when(repo.findById(6L)).thenReturn(Optional.of(simulada));

        servicio.cambiarEstado(6L, EstadoAtencion.CANCELADA, null, "Recepción", "x", null);

        verify(cupos, never()).liberar(any(), any());
    }

    @Test
    void noPermiteSaltarseEstados() {
        Appointment cita = nueva();
        cita.setEstado(EstadoAtencion.SOLICITADA);

        assertThatThrownBy(() -> servicio.aplicar(cita, EstadoAtencion.CERRADA, "Recepción", "x"))
                .hasMessageContaining("400");
    }

    @Test
    void laLimpiezaSoloEliminaReservasSimuladasTerminadas() {
        Appointment simulada = nueva();
        simulada.setId(8L);
        when(repo.findBySimuladaTrueAndEstadoInAndActualizadaEnBefore(any(), any())).thenReturn(List.of(simulada));

        assertThat(servicio.eliminarSimuladasTerminadas(Fixtures.RELOJ.instant())).isEqualTo(1);
        verify(historial).deleteByAtencionIdIn(List.of(8L));
        verify(repo).deleteAll(List.of(simulada));
    }

    private Appointment nueva() {
        Appointment a = new Appointment();
        a.setPacienteNombre("Ana Pérez");
        a.setServicioId(1L);
        a.setFechaHora(LocalDateTime.of(2026, 10, 20, 9, 0));
        return a;
    }
}
