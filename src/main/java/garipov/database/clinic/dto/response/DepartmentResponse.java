package garipov.database.clinic.dto.response;

import garipov.database.clinic.entity.Department;

public record DepartmentResponse(
		Long id,
		String name,
		Integer floor,
		String description
) {
	public static DepartmentResponse from(Department department) {
		return new DepartmentResponse(
				department.getId(),
				department.getName(),
				department.getFloor(),
				department.getDescription()
		);
	}
}