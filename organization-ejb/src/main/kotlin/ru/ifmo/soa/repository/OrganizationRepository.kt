package ru.ifmo.soa.repository

import jakarta.enterprise.context.ApplicationScoped
import jakarta.persistence.EntityManager
import jakarta.persistence.PersistenceContext
import ru.ifmo.soa.model.*
import java.time.LocalDate

@ApplicationScoped
class OrganizationRepository {
    @field:PersistenceContext
    private lateinit var entityManager: EntityManager

    fun allModels(): List<Organization> =
        entityManager.createQuery("select o from OrganizationEntity o order by o.id", OrganizationEntity::class.java)
            .resultList.map { it.toModel() }

    fun withEmployeeCountBetween(minimum: Int, maximum: Int, page: Int, size: Int): OrganizationPage {
        val total = (entityManager.createQuery(
            """select count(o.id) from OrganizationEntity o
               where (select count(e.id) from EmployeeEntity e where e.organization = o)
               between :minimum and :maximum""",
            java.lang.Long::class.java,
        )
            .setParameter("minimum", minimum.toLong())
            .setParameter("maximum", maximum.toLong())
            .singleResult as Number).toInt()
        val items = entityManager.createQuery(
            """select o from OrganizationEntity o
               where (select count(e.id) from EmployeeEntity e where e.organization = o)
               between :minimum and :maximum
               order by o.id""",
            OrganizationEntity::class.java,
        )
            .setParameter("minimum", minimum.toLong())
            .setParameter("maximum", maximum.toLong())
            .setFirstResult(((page - 1L) * size).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            .setMaxResults(size)
            .resultList.map { it.toModel() }
        return OrganizationPage(total, page, size, items)
    }

    fun payrollSnapshot(): PayrollSnapshot {
        val row = entityManager.createNativeQuery(
            """select source.revision, count(distinct o.id), count(e.id),
                      count(e.id) filter (where e.salary is not null and e.salary >= 0 and e.salary < 'Infinity'::double precision),
                      count(e.id) filter (where e.salary is null),
                      count(e.id) filter (where e.salary is not null and (e.salary < 0 or e.salary >= 'Infinity'::double precision)),
                      coalesce(sum(e.salary) filter (where e.salary is not null and e.salary >= 0 and e.salary < 'Infinity'::double precision), 0)
               from s389491.lab3_source_revision source
               left join s389491.organizations o on true
               left join s389491.employees e on e.organization_id = o.id
               where source.id = 1
               group by source.revision""",
        ).singleResult as Array<*>
        return PayrollSnapshot(
            revision = (row[0] as Number).toLong(),
            organizationCount = (row[1] as Number).toLong(),
            employeeCount = (row[2] as Number).toLong(),
            employeesWithSalary = (row[3] as Number).toLong(),
            employeesWithoutSalary = (row[4] as Number).toLong(),
            employeesWithInvalidSalary = (row[5] as Number).toLong(),
            monthlyPayrollRub = (row[6] as Number).toDouble(),
        )
    }

    fun modelById(id: Int): Organization? = entityManager.find(OrganizationEntity::class.java, id)?.toModel()
    fun entityById(id: Int): OrganizationEntity? = entityManager.find(OrganizationEntity::class.java, id)

    fun create(input: OrganizationInput): Organization {
        val entity = OrganizationEntity().apply {
            name = input.name
            coordinatesX = input.coordinates.x
            coordinatesY = input.coordinates.y
            creationDate = LocalDate.now()
            annualTurnover = input.annualTurnover
            fullName = input.fullName
            type = input.type
            street = input.postalAddress.street
        }
        entityManager.persist(entity)
        entityManager.flush()
        return entity.toModel()
    }

    fun update(id: Int, input: OrganizationInput): Organization? {
        val entity = entityManager.find(OrganizationEntity::class.java, id) ?: return null
        entity.name = input.name
        entity.coordinatesX = input.coordinates.x
        entity.coordinatesY = input.coordinates.y
        entity.annualTurnover = input.annualTurnover
        entity.fullName = input.fullName
        entity.type = input.type
        entity.street = input.postalAddress.street
        entityManager.flush()
        return entity.toModel()
    }

    fun removeOrganization(id: Int): Boolean {
        val entity = entityManager.find(OrganizationEntity::class.java, id) ?: return false
        entityManager.remove(entity)
        return true
    }
}
