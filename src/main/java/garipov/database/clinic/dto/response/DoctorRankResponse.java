package garipov.database.clinic.dto.response;

import garipov.database.clinic.entity.Doctor;

public record DoctorRankResponse(
		long rank,
		Long doctorId,
		String firstName,
		String lastName,
		long appointments
) {
	public static DoctorRankResponse from(Doctor doctor, long rank, long appointments) {
		return new DoctorRankResponse(rank, doctor.getId(), doctor.getFirstName(),
				doctor.getLastName(), appointments);
	}
}
