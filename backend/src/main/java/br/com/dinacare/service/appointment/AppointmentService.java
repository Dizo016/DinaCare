package br.com.dinacare.service.appointment;

import br.com.dinacare.domain.appointment.*;
import br.com.dinacare.domain.client.Client;
import br.com.dinacare.domain.client.ClientMapper;
import br.com.dinacare.domain.client.ClientResponse;
import br.com.dinacare.domain.procedure.Procedure;
import br.com.dinacare.domain.user.User;
import br.com.dinacare.domain.user.WorkDays;
import br.com.dinacare.repository.appointment.AppointmentRepository;
import br.com.dinacare.repository.client.ClientRepository;
import br.com.dinacare.repository.procedure.ProcedureRepository;
import br.com.dinacare.repository.user.UserRepository;
import jakarta.persistence.EntityNotFoundException;
import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import br.com.dinacare.domain.appointment.RevenueResponse.DailyRevenue;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@Transactional
@RequiredArgsConstructor
public class AppointmentService {

    private final AppointmentRepository appointmentRepository;
    private final UserRepository userRepository;
    private final ClientRepository clientRepository;
    private final ProcedureRepository procedureRepository;

    public AppointmentResponse create(AppointmentRequest request) {
        //Busco se há usuário(profissional de beleza) cadastrado, cliente e procedimento
        User user = userRepository.findById(request.userId()).orElseThrow(() -> new EntityNotFoundException("User not found"));
        Client client = clientRepository.findById(request.clientId()).orElseThrow(() -> new EntityNotFoundException("Client not found"));
        Procedure procedure = procedureRepository.findById(request.procedureId()).orElseThrow(() -> new EntityNotFoundException("Procedure not found"));

        validateSchedule(user, request.startTime(), procedure);

        Appointment appointment = AppointmentMapper.toEntity(request, user, client, procedure);

        return AppointmentMapper.toResponse(appointmentRepository.save(appointment));
    }

    public AppointmentResponse createPublic(PublicAppointmentRequest request) {
        User user = userRepository.findById(request.profissionalId())
                .orElseThrow(() -> new EntityNotFoundException("Profissional not found"));
        Procedure procedure = procedureRepository.findById(request.procedureId())
                .orElseThrow(() -> new EntityNotFoundException("Procedure not found"));
        Client client = clientRepository.findByPhone(request.clientPhone())
                .orElseGet(() -> clientRepository.save(
                        Client.builder()
                                .name(request.clientName())
                                .phone(request.clientPhone())
                                .build()
                ));
        validateSchedule(user, request.startTime(), procedure);
        Appointment appointment = Appointment.builder()
                .user(user)
                .client(client)
                .procedure(procedure)
                .duration(procedure.getDuration())
                .startTime(request.startTime())
                .endTime(request.startTime().plusMinutes(procedure.getDuration()))
                .chargedPrice(procedure.getPrice())
                .appointmentStatus(AppointmentStatus.SCHEDULED)
                .paymentStatus(PaymentStatus.PENDING)
                .build();
        return AppointmentMapper.toResponse(appointmentRepository.save(appointment));
    }

    public List<LocalTime> getAvailableSlots(UUID userId, LocalDate date) {
        User user = userRepository.findById(userId).orElseThrow(() -> new EntityNotFoundException("User not found"));
        WorkDays workDay = toWorkDay(date.getDayOfWeek());
        if (!user.getWorkDays().contains(workDay)) return List.of();

        List<Appointment> existing = appointmentRepository.findByUserAndStartTimeBetween(user, date.atStartOfDay(), date.atTime(LocalTime.MAX));

        List<LocalTime> slots = new ArrayList<>();

        LocalTime cursor = user.getEntryTime();
        boolean today = date.equals(LocalDate.now());
        LocalTime now = LocalTime.now();

        LocalTime end  = user.getExitTime();

        while (!cursor.isAfter(end.minusMinutes(30))) {

            if (today && !cursor.isAfter(now)) {
                cursor = cursor.plusMinutes(30);
                continue;
            }

            if (user.getLunchStartTime() != null && user.getLunchEndTime() != null) {
                if (!cursor.isBefore(user.getLunchStartTime()) && cursor.isBefore(user.getLunchEndTime())) {
                    cursor = cursor.plusMinutes(30);
                    continue;
                }
            }
            LocalDateTime slotStart = date.atTime(cursor);
            LocalDateTime slotEnd   = slotStart.plusMinutes(30);
            boolean ocupado = existing.stream()
                    .filter(a -> a.getAppointmentStatus() != AppointmentStatus.CANCELED)
                    .anyMatch(a -> a.getStartTime().isBefore(slotEnd) && a.getEndTime().isAfter(slotStart));
            if (!ocupado) slots.add(cursor);
            cursor = cursor.plusMinutes(30);
        }
        return slots;
    }

    public List<AppointmentResponse> findByUserAndDate(UUID userId, LocalDate date) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new EntityNotFoundException("User not found"));
        return appointmentRepository
                .findByUserAndStartTimeBetween(user, date.atStartOfDay(), date.atTime(LocalTime.MAX))
                .stream().map(AppointmentMapper::toResponse).toList();
    }

    public List<AppointmentResponse> findByUser(UUID userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new EntityNotFoundException("User not found"));
        return appointmentRepository.findByUser(user)
                .stream().map(AppointmentMapper::toResponse).toList();
    }

    public List<AppointmentResponse> findByClient(UUID clientId) {
        Client client = clientRepository.findById(clientId)
                .orElseThrow(() -> new EntityNotFoundException("Client not found"));
        return appointmentRepository.findByClient(client)
                .stream().map(AppointmentMapper::toResponse).toList();
    }

    public List<ClientResponse> findClientsByUser(UUID userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new EntityNotFoundException("User not found"));
        return appointmentRepository.findDistinctClientsByUser(user)
                .stream().map(ClientMapper::toResponse).toList();
    }

    public long countPendingByUser(UUID userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new EntityNotFoundException("User not found"));
        return appointmentRepository.countByUserAndAppointmentStatusNotAndStartTimeAfter(
                user, AppointmentStatus.CANCELED, LocalDateTime.now()
        );
    }

    public AppointmentResponse updateStatus(UUID id, AppointmentStatus status) {
        Appointment appointment = getById(id);
        appointment.setAppointmentStatus(status);
        return AppointmentMapper.toResponse(appointmentRepository.save(appointment));
    }

    public AppointmentResponse updatePayment(UUID id, PaymentStatus status) {
        Appointment appointment = getById(id);
        appointment.setPaymentStatus(status);
        return AppointmentMapper.toResponse(appointmentRepository.save(appointment));
    }

    public AppointmentResponse updateChargedPrice(UUID id, UpdateChargedPriceRequest request) {
        Appointment appointment = getById(id);
        appointment.setChargedPrice(request.chargedPrice());
        return AppointmentMapper.toResponse(appointmentRepository.save(appointment));
    }

    public void cancel(UUID id) {
        Appointment appointment = getById(id);
        appointment.setAppointmentStatus(AppointmentStatus.CANCELED);
        appointmentRepository.save(appointment);
    }

    public RevenueResponse getRevenue(UUID userId, LocalDate from, LocalDate to) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new EntityNotFoundException("User not found"));

        List<Appointment> paidAndCompleted = appointmentRepository
                .findByUserAndStartTimeBetween(user, from.atStartOfDay(), to.atTime(LocalTime.MAX))
                .stream()
                .filter(a -> a.getPaymentStatus() == PaymentStatus.PAID
                        && a.getAppointmentStatus() == AppointmentStatus.COMPLETED)
                .toList();

        BigDecimal total = paidAndCompleted.stream()
                .map(Appointment::getChargedPrice)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        int count = paidAndCompleted.size();

        BigDecimal ticketMedio = count == 0 ? BigDecimal.ZERO
                : total.divide(BigDecimal.valueOf(count), 2, RoundingMode.HALF_UP);

        // agrupa por dia
        Map<LocalDate, List<Appointment>> porDia = paidAndCompleted.stream()
                .collect(Collectors.groupingBy(a -> a.getStartTime().toLocalDate()));

        List<DailyRevenue> dailyList = porDia.entrySet().stream()
                .map(e -> {
                    BigDecimal dayTotal = e.getValue().stream()
                            .map(Appointment::getChargedPrice)
                            .reduce(BigDecimal.ZERO, BigDecimal::add);
                    return new DailyRevenue(e.getKey(), dayTotal, e.getValue().size());
                })
                .sorted(Comparator.comparing(DailyRevenue::date))
                .toList();

        return new RevenueResponse(total, count, ticketMedio, dailyList);
    }

    public DashboardResponse getDashboard(UUID userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new EntityNotFoundException("User not found"));

        LocalDate hoje = LocalDate.now();
        LocalDate inicioMes = hoje.withDayOfMonth(1);

        List<Appointment> todos = appointmentRepository.findByUser(user);

        // Agendamentos de hoje
        long agendamentosHoje = todos.stream()
                .filter(a -> a.getStartTime().toLocalDate().equals(hoje)
                        && a.getAppointmentStatus() != AppointmentStatus.CANCELED)
                .count();

        // Receita do mês (PAID + COMPLETED)
        BigDecimal receitaMes = todos.stream()
                .filter(a -> a.getPaymentStatus() == PaymentStatus.PAID
                        && a.getAppointmentStatus() == AppointmentStatus.COMPLETED
                        && !a.getStartTime().toLocalDate().isBefore(inicioMes))
                .map(Appointment::getChargedPrice)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        // Total de clientes únicos
        long totalClientes = appointmentRepository.findDistinctClientsByUser(user).size();

        // Taxa de conclusão
        long totalNaoCancelados = todos.stream()
                .filter(a -> a.getAppointmentStatus() != AppointmentStatus.CANCELED).count();
        long totalConcluidos = todos.stream()
                .filter(a -> a.getAppointmentStatus() == AppointmentStatus.COMPLETED).count();
        double taxaConclusao = totalNaoCancelados == 0 ? 0
                : (double) totalConcluidos / totalNaoCancelados * 100;

        // Receita dos últimos 6 meses
        List<DashboardResponse.MonthlyRevenue> ultimos6Meses = new java.util.ArrayList<>();
        for (int i = 5; i >= 0; i--) {
            LocalDate inicio = hoje.minusMonths(i).withDayOfMonth(1);
            LocalDate fim    = inicio.withDayOfMonth(inicio.lengthOfMonth());
            BigDecimal receita = todos.stream()
                    .filter(a -> a.getPaymentStatus() == PaymentStatus.PAID
                            && a.getAppointmentStatus() == AppointmentStatus.COMPLETED
                            && !a.getStartTime().toLocalDate().isBefore(inicio)
                            && !a.getStartTime().toLocalDate().isAfter(fim))
                    .map(Appointment::getChargedPrice)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            ultimos6Meses.add(new DashboardResponse.MonthlyRevenue(inicio.getMonth().toString(), inicio.getYear(), receita));
        }

        // Procedimento mais vendido
        String procMaisVendido = todos.stream()
                .filter(a -> a.getAppointmentStatus() != AppointmentStatus.CANCELED)
                .collect(Collectors.groupingBy(a -> a.getProcedure().getName(), Collectors.counting()))
                .entrySet().stream()
                .max(Map.Entry.comparingByValue())
                .map(Map.Entry::getKey)
                .orElse(null);

        // Cliente mais fiel
        String clienteMaisFiel = todos.stream()
                .filter(a -> a.getAppointmentStatus() != AppointmentStatus.CANCELED)
                .collect(Collectors.groupingBy(a -> a.getClient().getName(), Collectors.counting()))
                .entrySet().stream()
                .max(Map.Entry.comparingByValue())
                .map(e -> e.getKey() + " (" + e.getValue() + " agendamentos)")
                .orElse(null);

        // Melhor dia (maior receita em um único dia)
        String melhorDia = todos.stream()
                .filter(a -> a.getPaymentStatus() == PaymentStatus.PAID
                        && a.getAppointmentStatus() == AppointmentStatus.COMPLETED)
                .collect(Collectors.groupingBy(
                        a -> a.getStartTime().toLocalDate(),
                        Collectors.mapping(Appointment::getChargedPrice,
                                Collectors.reducing(BigDecimal.ZERO, BigDecimal::add))
                ))
                .entrySet().stream()
                .max(Map.Entry.comparingByValue())
                .map(e -> e.getKey().format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy"))
                        + " — R$ " + e.getValue().setScale(2, RoundingMode.HALF_UP))
                .orElse(null);

        // Próximos agendamentos do dia
        List<AppointmentResponse> proximosHoje = todos.stream()
                .filter(a -> a.getStartTime().toLocalDate().equals(hoje)
                        && a.getAppointmentStatus() != AppointmentStatus.CANCELED
                        && a.getStartTime().isAfter(LocalDateTime.now()))
                .sorted(Comparator.comparing(Appointment::getStartTime))
                .map(AppointmentMapper::toResponse)
                .toList();

        return new DashboardResponse(
                agendamentosHoje, receitaMes, totalClientes, taxaConclusao,
                ultimos6Meses, procMaisVendido, clienteMaisFiel, melhorDia, proximosHoje
        );
    }

    private void validateSchedule(User user, LocalDateTime startTime, Procedure procedure) {
        LocalDateTime end = startTime.plusMinutes(procedure.getDuration());
        boolean conflict = !appointmentRepository.findConflictingAppointments(user, startTime, end).isEmpty();
        if (conflict) throw new IllegalStateException("User already has an appointment in this time slot");
    }

    private WorkDays toWorkDay(DayOfWeek day) {
        return switch (day) {
            case MONDAY    -> WorkDays.MONDAY;
            case TUESDAY   -> WorkDays.TUESDAY;
            case WEDNESDAY -> WorkDays.WEDNESDAY;
            case THURSDAY  -> WorkDays.THURSDAY;
            case FRIDAY    -> WorkDays.FRIDAY;
            case SATURDAY  -> WorkDays.SATURDAY;
            case SUNDAY    -> WorkDays.SUNDAY;
        };
    }

    private Appointment getById(UUID id) {
        return appointmentRepository.findById(id)
                .orElseThrow(() -> new EntityNotFoundException("Appointment not found"));
    }
}