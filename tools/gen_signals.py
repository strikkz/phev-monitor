#!/usr/bin/env python3
"""Builds app/src/main/assets/signals.json for a first-generation Outlander PHEV (MY2014-2021).

Sources:
  tools/obdb_outlander_phev.json  - OBDb signal set (CC BY-SA 4.0, https://github.com/OBDb/Mitsubishi-Outlander-PHEV)
  tools/extra_signals.json        - forum-derived signals (SoC, pack voltage, temperatures, standard OBD PIDs)

Run:  python3 tools/gen_signals.py
"""
import json
import os
import re

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
MODEL_YEAR = 2017

# Screen group by OBDb "path"
GROUP_BY_PATH = {
    "Battery": "battery",
    "Battery.Cells": "cells",
    "Climate": "climate",
    "Drivetrain": "drive",
    "Engine": "engine",
    "Fuel": "engine",
    "Tires": "tires",
    "Trips": "body",
    "Electrical": "body",
    "Control": "drive",
}

GROUP_OVERRIDE = {
    "OPHEV_OBC_CHG_CNT_100V": "charging",
    "OPHEV_OBC_CHG_CNT_200V": "charging",
    "OPHEV_FLI": "engine",
}

RU = {
    "X_BMU_SOC": "Заряд (SoC) по BMU",
    "X_BMU_SOC_DISP": "Заряд (SoC) для дисплея",
    "X_BMU_PACK_V": "Напряжение батареи",
    "X_BMU_T_MAX": "Макс. температура батареи",
    "X_BMU_T_MAX_ID": "Датчик макс. температуры",
    "X_BMU_T_MIN": "Мин. температура батареи",
    "X_BMU_T_MIN_ID": "Датчик мин. температуры",
    "X_BMU_I": "Ток батареи (+ заряд / − разряд)",
    "X_ENG_RPM": "Обороты ДВС",
    "X_ENG_ECT": "Температура ОЖ двигателя",
    "X_VSS": "Скорость",
    "X_ENG_LOAD": "Нагрузка ДВС",
    "X_FUEL": "Уровень топлива",
    "X_AAT": "Наружная температура",
    "X_ECU_V": "Напряжение блока ДВС (12 В)",
    "X_ENG_RUNTIME": "Работа ДВС с момента запуска",
    "OPHEV_BMU_CELL_MAX_V": "Макс. напряжение ячейки",
    "OPHEV_BMU_CELL_MAX_ID": "Ячейка с макс. напряжением",
    "OPHEV_BMU_CELL_MIN_V": "Мин. напряжение ячейки",
    "OPHEV_BMU_CELL_MIN_ID": "Ячейка с мин. напряжением",
    "OPHEV_BMU_RES_MAX": "Макс. внутр. сопротивление ячейки",
    "OPHEV_BMU_RES_MIN": "Мин. внутр. сопротивление ячейки",
    "OPHEV_BMU_CAP": "Ёмкость батареи",
    "OPHEV_BMU_REM_CAP": "Остаток заряда",
    "OPHEV_BMU_MAX_IN_P": "Макс. мощность заряда",
    "OPHEV_BMU_MAX_OUT_P": "Макс. мощность отдачи",
    "OPHEV_BMU_CELL_DIFF_V": "Разброс напряжений ячеек",
    "OPHEV_BMU_CELL_TGT_V": "Целевое напряжение ячейки",
    "OPHEV_BMU_OR_SUPPLY_V": "Питание BMU (OR)",
    "OPHEV_BMU_IGCT_SUPPLY_V": "Питание BMU (зажигание)",
    "OPHEV_BMU_FAN_DUTY": "Вентилятор охлаждения батареи",
    "OPHEV_BMU_CELL_AVG_V": "Среднее напряжение ячейки",
    "OPHEV_BMU_DIFF_LIMIT_V": "Порог ошибки разброса",
    "OPHEV_BMU_RES_DIFF_MAX": "Макс. разница сопротивлений",
    "OPHEV_OBC_CHG_CNT_100V": "Зарядок от 100–120 В",
    "OPHEV_OBC_CHG_CNT_200V": "Зарядок от 200–240 В",
    "OPHEV_RMOT_COOLANT_T": "ОЖ заднего мотора/инвертора",
    "OPHEV_RMOT_CAP_V": "Напряжение конденсатора заднего инвертора",
    "OPHEV_FMOT_COOLANT_T": "ОЖ переднего мотора/инвертора",
    "OPHEV_FMOT_CAP_V": "Напряжение конденсатора переднего инвертора",
    "OPHEV_FMOT_COIL_MAX_T": "Обмотка переднего мотора, макс.",
    "OPHEV_FMOT_IGBT_MAX_T": "Транзисторы переднего инвертора, макс.",
    "OPHEV_FMOT_CPU_T": "Процессор переднего инвертора",
    "OPHEV_FMOT_IGBT_EST_T": "Транзисторы переднего инвертора, расч.",
    "OPHEV_FMOT_CAP_T": "Конденсатор переднего инвертора",
    "OPHEV_FMOT_IGBT1_T": "Транзистор 1 переднего инвертора",
    "OPHEV_FMOT_IGBT2_T": "Транзистор 2 переднего инвертора",
    "OPHEV_FMOT_IGBT3_T": "Транзистор 3 переднего инвертора",
    "OPHEV_FMOT_COIL_U_T": "Обмотка U переднего мотора",
    "OPHEV_FMOT_COIL_W_T": "Обмотка W переднего мотора",
    "OPHEV_FMOT_COOLANT_REQ": "Запрос потока ОЖ (перед. мотор)",
    "OPHEV_FMOT_CPU_TIME": "Наработка процессора перед. инвертора",
    "OPHEV_FMOT_SW_VER": "Версия ПО перед. мотора",
    "OPHEV_EV_SUPPLY_V": "Питание блока EV",
    "OPHEV_EV_IG1_V": "Питание блока EV (IG1)",
    "OPHEV_EV_BRAKE_P": "Давление в тормозах",
    "OPHEV_EV_SEL_P": "Селектор: P",
    "OPHEV_EV_SEL_R": "Селектор: R",
    "OPHEV_EV_SEL_N": "Селектор: N",
    "OPHEV_EV_SEL_D": "Селектор: D",
    "OPHEV_EV_SEL_B": "Уровень рекуперации",
    "OPHEV_AC_INTERIOR_T": "Температура в салоне",
    "OPHEV_AC_AIR_THERMO_SNS": "Датчик температуры воздуха",
    "OPHEV_AC_PRES": "Давление хладагента (датчик, В)",
    "OPHEV_AC_SOLAR_SNS": "Датчик солнца",
    "OPHEV_AC_ECT": "ОЖ двигателя (климат)",
    "OPHEV_AC_AAT": "Наружная температура (климат)",
    "OPHEV_AC_RPM": "Обороты ДВС (климат)",
    "OPHEV_AC_VSS": "Скорость (климат)",
    "OPHEV_AC_OUTPUT_VSS_DR": "Скорость обдува, водитель",
    "OPHEV_AC_OUTPUT_VSS_AS": "Скорость обдува, пассажир",
    "OPHEV_AC_OUTPUT_MODE": "Режим обдува",
    "OPHEV_AC_SWITCH": "Кнопка A/C",
    "OPHEV_AC_A_C_COMPRESSOR_DRIVE_REQUEST": "Запрос компрессора",
    "OPHEV_AC_IDLE_UP_REQUEST": "Запрос повышения холостых",
    "OPHEV_AC_LEAK_INDICATOR_20": "Индикатор утечки (20%)",
    "OPHEV_AC_LEAK_INDICATOR": "Индикатор утечки хладагента",
    "OPHEV_AC_DRIVER_T": "Уставка, водитель",
    "OPHEV_AC_PASSENGER_T": "Уставка, пассажир",
    "OPHEV_AC_DRIVER_T_CORR": "Уставка с коррекцией, водитель",
    "OPHEV_AC_PASSENGER_T_CORR": "Уставка с коррекцией, пассажир",
    "OPHEV_AC_A_C_COMPRESSOR_DRIVE_FLAG": "Компрессор работает",
    "OPHEV_AC_SYSTEM_WORK_TIME": "Наработка системы климата",
    "OPHEV_AC_COMPRESSOR_ON_OFF_COUNT": "Включений компрессора",
    "OPHEV_AC_REAR_DEFOGGER_ON_OFF_COUNT": "Включений обогрева заднего стекла",
    "OPHEV_AC_MAX_PRES": "Макс. давление (датчик, В)",
    "OPHEV_AC_CONDITIONER_WORK_TIME": "Наработка кондиционера",
    "OPHEV_AC_COMPRESSOR_WORK_TIME": "Наработка компрессора",
    "OPHEV_AC_RECIRCULATION_TIME": "Время рециркуляции",
    "OPHEV_AC_FAN_M1_WORK_TIME": "Наработка вентилятора M1",
    "OPHEV_AC_FAN_M2_WORK_TIME": "Наработка вентилятора M2",
    "OPHEV_AC_HV_I": "Ток климата (высоковольтный)",
    "OPHEV_AC_HV_V": "Напряжение климата (высоковольтное)",
    "OPHEV_AC_HEATER_STEP": "Ступень электронагревателя",
    "OPHEV_AC_HEATER_P": "Мощность электронагревателя",
    "OPHEV_COMP_ODO": "Пробег электрокомпрессора",
    "OPHEV_FLI": "Уровень топлива (панель)",
    "OPHEV_ODO": "Пробег",
    "OPHEV_DASHBOARD_V": "Напряжение панели приборов",
    "OPHEV_MILEAGE_BEFORE_SERVICING": "До ТО, км",
    "OPHEV_PERIOD_BEFORE_SERVICING_MONTHS": "До ТО, месяцев",
    "OPHEV_KEYLESS_BUTTON": "Кнопка бесключевого доступа",
    "OPHEV_ACC_TARGETS": "Цели адаптивного круиза",
    "OPHEV_LDW_SUPPLY_V": "Питание LDW",
    "OPHEV_MPI_BATTERY_V": "Аккумулятор 12 В (ДВС)",
    "OPHEV_MPI_VSS": "Скорость (ДВС)",
    "OPHEV_MPI_CRANK_ANGLE_SNS": "Обороты (датчик коленвала)",
    "OPHEV_MPI_TGT_IDLE_RPM": "Целевые обороты ХХ",
    "OPHEV_MPI_IAT": "Температура впускного воздуха",
    "OPHEV_MPI_ECT": "Температура ОЖ ДВС",
    "OPHEV_BP": "Давление наддува",
    "OPHEV_MPI_MANIFOLD_PRES": "Давление во впуске",
    "OPHEV_MPI_AIR_FLOW_SNS_V": "Датчик расхода воздуха, В",
    "OPHEV_MPI_ENGINE_LOAD": "Нагрузка ДВС (MPI)",
    "OPHEV_MPI_IGN_ADVANCE": "Угол опережения зажигания",
    "OPHEV_MPI_INJECTOR_DRIVE_TIME": "Время впрыска",
    "OPHEV_MPI_SHORT_TERM_FUEL_CORRECTION": "Краткосрочная коррекция топлива",
    "OPHEV_MPI_LONG_TERM_FUEL_CORRECTION": "Долгосрочная коррекция топлива",
    "OPHEV_MPI_VVT_PHASE_ANGLE": "Фаза газораспределения",
    "OPHEV_MPI_COOLING_FAN_DUTY": "Вентилятор радиатора",
    "OPHEV_COOLING_FAN_DUTY": "Вентилятор радиатора (2)",
    "OPHEV_ABS_FL_VSS": "Скорость колеса ПЛ",
    "OPHEV_ABS_FR_VSS": "Скорость колеса ПП",
    "OPHEV_ABS_RL_VSS": "Скорость колеса ЗЛ",
    "OPHEV_ABS_RR_VSS": "Скорость колеса ЗП",
    "OPHEV_AWC_4WD_MODE": "Режим полного привода",
    "OPHEV_AWC_STEERING_ANGLE": "Угол руля",
    "OPHEV_AWC_ACCELERATOR_POSITION": "Педаль акселератора",
    "OPHEV_AWC_YAW_RATE_DEGREES_SEC": "Скорость рыскания",
    "OPHEV_AWC_LATERAL_G": "Поперечное ускорение",
    "OPHEV_AWC_LONGITUDINAL_G": "Продольное ускорение",
    "OPHEV_AWC_PARKING_BRAKE": "Стояночный тормоз",
    "OPHEV_AWC_MILEAGE": "Пробег (AWC)",
    "OPHEV_POWER_STEER_MOTOR": "Мотор ЭУР",
    "OPHEV_TP_FL": "Давление шины ПЛ",
    "OPHEV_TT_FL": "Температура шины ПЛ",
    "OPHEV_TP_FR": "Давление шины ПП",
    "OPHEV_TT_FR": "Температура шины ПП",
    "OPHEV_TP_RL": "Давление шины ЗЛ",
    "OPHEV_TT_RL": "Температура шины ЗЛ",
    "OPHEV_TP_RR": "Давление шины ЗП",
    "OPHEV_TT_RR": "Температура шины ЗП",
    "OPHEV_TP_SPARE": "Давление запасного колеса",
    "OPHEV_TT_SPARE": "Температура запасного колеса",
}

ECU_NAMES = {
    "761": "BMU — батарея",
    "765": "OBC — бортовое ЗУ",
    "753": "Задний мотор (RMCU)",
    "755": "Передний мотор (FMCU)",
    "7E0": "Двигатель (MPI)",
    "7E2": "PHEV-ECU",
    "688": "Климат (A/C)",
    "6A0": "Панель приборов",
    "600": "KOS / TPMS",
    "724": "Электрокомпрессор",
    "73A": "EV-блок",
    "784": "ABS/ASC",
    "796": "ЭУР",
    "7B6": "AWC (полный привод)",
    "718": "Адаптивный круиз",
    "71A": "LDW",
}
for i, h in enumerate(["61E", "62E", "63E", "64E", "65E", "66E", "67E", "68E", "69E", "6AE", "6BE"], start=1):
    ECU_NAMES[h] = f"CMU {i} — модуль батареи"


# Signals that real data from a 2017 car showed to be wrong or meaningless (diagnostics file, Dec 2026).
BLACKLIST = {
    "OPHEV_BMU_DIFF_LIMIT_V",   # 6 mV while the real spread was 11 mV with no error: not a limit
    "OPHEV_BMU_FAN_DUTY",       # always 100 (also in a forum sample from another car)
    "OPHEV_FMOT_IGBT3_T",       # 120 °C with all other inverter sensors at 7 °C
    "OPHEV_FMOT_COIL_W_T",      # raw 0 (-40 °C)
    "OPHEV_TP_SPARE", "OPHEV_TT_SPARE",  # no sensor in the spare wheel
    # Gear selector bits read P=R=N=D=0 while the car stood in P, and "B" stayed 1 both parked and driving
    "OPHEV_EV_SEL_P", "OPHEV_EV_SEL_R", "OPHEV_EV_SEL_N", "OPHEV_EV_SEL_D", "OPHEV_EV_SEL_B",
    "OPHEV_MPI_ENGINE_LOAD",    # 0 % while calculated load (21 1A) and OBD load (01 04) both read 75.7 %
    "OPHEV_BP",                 # boost pressure: the 2.0 MIVEC engine has no turbo, always 0
}

# Plausible but not confirmed by a second value or by the dashboard: shown with β.
UNCONFIRMED = {
    "OPHEV_AC_SYSTEM_WORK_TIME", "OPHEV_AC_COMPRESSOR_ON_OFF_COUNT", "OPHEV_AC_FAN_M1_WORK_TIME",
    "OPHEV_AC_FAN_M2_WORK_TIME", "OPHEV_AC_CONDITIONER_WORK_TIME", "OPHEV_AC_COMPRESSOR_WORK_TIME",
    "OPHEV_AC_RECIRCULATION_TIME", "OPHEV_AC_AAT", "OPHEV_FMOT_COOLANT_REQ", "OPHEV_MPI_TGT_IDLE_RPM",
    "OPHEV_ACC_TARGETS", "OPHEV_BMU_CELL_TGT_V", "OPHEV_BMU_RES_MAX", "OPHEV_BMU_RES_MIN",
    "OPHEV_BMU_RES_DIFF_MAX", "OPHEV_AC_PRES", "OPHEV_AC_MAX_PRES",
    "OPHEV_AC_HV_I", "OPHEV_AC_HV_V", "OPHEV_AC_HEATER_STEP", "OPHEV_AC_HEATER_P",
}

# BMU 21 02 returns 12 slots per CMU (8 cells + 4 empty FF FE), 12 CMU positions; CMU 6 does not exist.
# BMU 21 03 returns 6 slots per CMU (5 temperature sensors + 1 empty). The min/max ids in 21 01 are
# 0-based slot numbers of these lists. Verified on real 2017 data.
CELL_MODULES = [0, 1, 2, 3, 4, 6, 7, 8, 9, 10]


def bmu_cells():
    sigs = []
    for rank, mi in enumerate(CELL_MODULES):
        for p in range(8):
            n = rank * 8 + p + 1
            slot = mi * 12 + p
            sigs.append({"id": "OPHEV_BMU_CELL_%02d_V" % n, "name": "Ячейка %d" % n, "group": "cells",
                         "bix": slot * 16, "len": 16, "div": 1000, "unit": "volts"})
    return sigs


def bmu_temps():
    sigs = []
    for rank, mi in enumerate(CELL_MODULES):
        for p in range(5):
            n = rank * 5 + p + 1
            slot = mi * 6 + p
            sigs.append({"id": "X_BMU_TEMP_%02d" % n, "name": "Модуль %d, датчик %d" % (rank + 1, p + 1),
                         "group": "cells", "bix": slot * 8, "len": 8, "add": -40, "unit": "celsius", "beta": True})
    return sigs


def applies(cmd):
    f = cmd.get("filter")
    if f is None:
        return True
    if "years" in f and MODEL_YEAR in f["years"]:
        return True
    lo = f.get("from", -10**9)
    hi = f.get("to", 10**9)
    return lo <= MODEL_YEAR <= hi


def main():
    obdb = json.load(open(os.path.join(HERE, "obdb_outlander_phev.json")))
    extra = json.load(open(os.path.join(HERE, "extra_signals.json")))
    out = []
    for src, cmds in (("obdb", obdb["commands"]), ("forum", extra["commands"])):
        for c in cmds:
            if src == "obdb":
                if not applies(c) or len(c["hdr"]) != 3 or "din" in c:
                    continue
                if "22" in c["cmd"]:  # second-generation body controller (UDS)
                    continue
            ((svc, pid),) = c["cmd"].items()
            sigs = []
            if src == "obdb" and c["hdr"] == "688" and c["rax"] == "689":
                # On a 2017 car 688 answers from 511 only; 689 gave no answer (diagnostics file, Dec 2026)
                c = dict(c, rax="511")
            if c["hdr"] == "761" and svc == "21" and pid == "02":
                out.append({"hdr": "761", "rax": "762", "svc": "21", "pid": "02", "freq": 2.0, "src": "obdb+fix",
                            "signals": bmu_cells()})
                out.append({"hdr": "761", "rax": "762", "svc": "21", "pid": "03", "freq": 5.0, "src": "real-data",
                            "signals": bmu_temps()})
                continue
            for s in c["signals"]:
                if s["id"] in BLACKLIST:
                    continue
                fmt = dict(s["fmt"])
                sid = s["id"]
                name = s.get("name", sid)
                m = re.match(r"OPHEV_BMU_CELL_(\d+)_V$", sid)
                cm = re.match(r"OPHEV_CMU_(\d+)_V$", sid)
                dm = re.match(r"OPHEV_DBCAM(\d+)_(ODO_)?RAW_CNT$", sid)
                if m:
                    ru = f"Ячейка {int(m.group(1))}"
                    group = "cells"
                elif cm:
                    ru = f"Модуль CMU {int(cm.group(1))}"
                    group = "cells"
                elif dm:
                    n = int(dm.group(1))
                    group = "charging"
                    if dm.group(2):
                        ru = f"Калибровка DBCAM {n}: пробег"
                        fmt.update({"mul": 6.4, "unit": "kilometers"})  # raw = km / 6.4
                        sid = f"X_DBCAM{n}_KM"
                    else:
                        ru = f"Калибровка DBCAM {n}: ёмкость"
                        fmt.update({"div": 10, "unit": "ampereHours"})
                        sid = f"X_DBCAM{n}_AH"
                else:
                    ru = RU.get(sid, name)
                    group = GROUP_OVERRIDE.get(sid) or GROUP_BY_PATH.get(s.get("path", ""), "other")
                    if sid.startswith("X_BMU"):
                        group = "battery"
                    elif sid.startswith("X_"):
                        group = "engine"
                sig = {
                    "id": sid,
                    "name": ru,
                    "group": group,
                    "bix": fmt.get("bix", 0),
                    "len": fmt["len"],
                    "unit": fmt.get("unit", "scalar"),
                }
                for k in ("mul", "div", "add"):
                    if k in fmt:
                        sig[k] = fmt[k]
                if fmt.get("blsb"):
                    sig["le"] = True
                if fmt.get("signed"):
                    sig["signed"] = True
                if s.get("beta") or sid in UNCONFIRMED:
                    sig["beta"] = True
                if sid == "OPHEV_FMOT_COOLANT_REQ":
                    sig["unit"] = "scalar"  # OBDb says litres; meaning unknown
                sigs.append(sig)
            freq = max(float(c.get("freq", 1)), 1.0)
            out.append({
                "hdr": c["hdr"], "rax": c["rax"], "svc": svc, "pid": pid,
                "freq": freq, "src": src, "signals": sigs,
            })
    # Merge forum signals into existing OBDb commands with the same request
    merged = {}
    order = []
    for c in out:
        key = (c["hdr"], c["rax"], c["svc"], c["pid"])
        if key in merged:
            merged[key]["signals"].extend(c["signals"])
            merged[key]["freq"] = min(merged[key]["freq"], c["freq"])
        else:
            merged[key] = c
            order.append(key)
    commands = [merged[k] for k in order]
    used_hdrs = sorted({c["hdr"] for c in commands})
    ecus = [{"hdr": h, "rax": next(c["rax"] for c in commands if c["hdr"] == h),
             "name": ECU_NAMES.get(h, h)} for h in used_hdrs]
    doc = {
        "about": "Outlander PHEV (1st gen) signals. Based on OBDb (CC BY-SA 4.0, github.com/OBDb/Mitsubishi-Outlander-PHEV) "
                 "and myoutlanderphev.com forum research.",
        "modelYear": MODEL_YEAR,
        "ecus": ecus,
        "commands": commands,
    }
    path = os.path.join(ROOT, "app", "src", "main", "assets", "signals.json")
    with open(path, "w", encoding="utf-8") as f:
        json.dump(doc, f, ensure_ascii=False, indent=1)
    n = sum(len(c["signals"]) for c in commands)
    print(f"{len(commands)} commands, {n} signals, {len(ecus)} ECUs -> {path}")


if __name__ == "__main__":
    main()
