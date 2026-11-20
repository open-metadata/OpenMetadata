/*
 *  Copyright 2026 Collate.
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
import { expect, Page } from '@playwright/test';
import { DOMAIN_TAGS } from '../../constant/config';
import { BusinessProcessClass } from '../../support/entity/BusinessProcessClass';
import { TableClass } from '../../support/entity/TableClass';
import { performAdminLogin } from '../../utils/admin';
import { redirectToHomePage } from '../../utils/common';
import { test } from '../fixtures/pages';

const businessProcess = new BusinessProcessClass();
const drawn = new BusinessProcessClass();
const designed = new BusinessProcessClass();
const vendored = new BusinessProcessClass();
const publishable = new BusinessProcessClass();
const autosaved = new BusinessProcessClass();
const described = new BusinessProcessClass();
const leaving = new BusinessProcessClass();
const pruned = new BusinessProcessClass();
const laned = new BusinessProcessClass();
const paneled = new BusinessProcessClass();
const focused = new BusinessProcessClass();
const gripped = new BusinessProcessClass();
const jittered = new BusinessProcessClass();
const nested = new BusinessProcessClass();
const resized = new BusinessProcessClass();
const steady = new BusinessProcessClass();
const dragged = new BusinessProcessClass();
const table = new TableClass();

const bounds = (x: number, y: number, width: number, height: number) =>
  `<dc:Bounds x="${x}" y="${y}" width="${width}" height="${height}"/>`;

const VENDOR_META = '<vendor:meta id="V1" key="a"/>';

const VENDOR_PROCESS_BPMN = `<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI" xmlns:dc="http://www.omg.org/spec/DD/20100524/DC" xmlns:di="http://www.omg.org/spec/DD/20100524/DI" xmlns:vendor="urn:vendor" id="Defs_1" targetNamespace="urn:t">
  <bpmn:process id="Process_1">
    <bpmn:startEvent id="Start_1"/>
    <bpmn:task id="Task_1" name="Work"><bpmn:extensionElements>${VENDOR_META}</bpmn:extensionElements></bpmn:task>
    <vendor:unknown id="U1">keep me</vendor:unknown>
    <bpmn:sequenceFlow id="Flow_1" sourceRef="Start_1" targetRef="Task_1"/>
  </bpmn:process>
  <bpmndi:BPMNDiagram id="Diagram_1">
    <bpmndi:BPMNPlane id="Plane_1" bpmnElement="Process_1">
      <bpmndi:BPMNShape id="Start_1_di" bpmnElement="Start_1">${bounds(
        100,
        100,
        36,
        36
      )}</bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="Task_1_di" bpmnElement="Task_1">${bounds(
        200,
        78,
        100,
        80
      )}</bpmndi:BPMNShape>
      <bpmndi:BPMNEdge id="Flow_1_di" bpmnElement="Flow_1"><di:waypoint x="136" y="118"/><di:waypoint x="200" y="118"/></bpmndi:BPMNEdge>
    </bpmndi:BPMNPlane>
  </bpmndi:BPMNDiagram>
</bpmn:definitions>`;

const ORDER_PROCESS_BPMN = `<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
  xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI"
  xmlns:dc="http://www.omg.org/spec/DD/20100524/DC"
  xmlns:di="http://www.omg.org/spec/DD/20100524/DI"
  id="Definitions_1" targetNamespace="http://example.org/process">
  <bpmn:dataStore id="OrdersStore" name="Orders DB"/>
  <bpmn:process id="Process_1" isExecutable="false">
    <bpmn:startEvent id="Start_1" name="Order placed"><bpmn:outgoing>Flow_1</bpmn:outgoing></bpmn:startEvent>
    <bpmn:task id="Task_1" name="Store order">
      <bpmn:incoming>Flow_1</bpmn:incoming>
      <bpmn:dataOutputAssociation id="Output_1"><bpmn:targetRef>DataStoreRef_1</bpmn:targetRef></bpmn:dataOutputAssociation>
    </bpmn:task>
    <bpmn:dataStoreReference id="DataStoreRef_1" name="Orders DB" dataStoreRef="OrdersStore"/>
    <bpmn:sequenceFlow id="Flow_1" sourceRef="Start_1" targetRef="Task_1"/>
  </bpmn:process>
  <bpmndi:BPMNDiagram id="Diagram_1">
    <bpmndi:BPMNPlane id="Plane_1" bpmnElement="Process_1">
      <bpmndi:BPMNShape id="Start_1_di" bpmnElement="Start_1">${bounds(
        100,
        100,
        36,
        36
      )}</bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="Task_1_di" bpmnElement="Task_1">${bounds(
        200,
        78,
        100,
        80
      )}</bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="DataStoreRef_1_di" bpmnElement="DataStoreRef_1">${bounds(
        235,
        230,
        50,
        50
      )}</bpmndi:BPMNShape>
      <bpmndi:BPMNEdge id="Flow_1_di" bpmnElement="Flow_1">
        <di:waypoint x="136" y="118"/><di:waypoint x="200" y="118"/>
      </bpmndi:BPMNEdge>
    </bpmndi:BPMNPlane>
  </bpmndi:BPMNDiagram>
</bpmn:definitions>`;

const PUBLISHABLE_BPMN = `<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI" xmlns:dc="http://www.omg.org/spec/DD/20100524/DC" xmlns:di="http://www.omg.org/spec/DD/20100524/DI" id="Defs_1" targetNamespace="urn:t">
  <bpmn:process id="Process_1">
    <bpmn:startEvent id="Start_1"/>
    <bpmn:task id="Task_1" name="Approve invoice"/>
    <bpmn:endEvent id="End_1"/>
    <bpmn:sequenceFlow id="Flow_1" sourceRef="Start_1" targetRef="Task_1"/>
    <bpmn:sequenceFlow id="Flow_2" sourceRef="Task_1" targetRef="End_1"/>
  </bpmn:process>
  <bpmndi:BPMNDiagram id="Diagram_1">
    <bpmndi:BPMNPlane id="Plane_1" bpmnElement="Process_1">
      <bpmndi:BPMNShape id="Start_1_di" bpmnElement="Start_1">${bounds(
        100,
        100,
        36,
        36
      )}</bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="Task_1_di" bpmnElement="Task_1">${bounds(
        200,
        78,
        100,
        80
      )}</bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="End_1_di" bpmnElement="End_1">${bounds(
        360,
        100,
        36,
        36
      )}</bpmndi:BPMNShape>
      <bpmndi:BPMNEdge id="Flow_1_di" bpmnElement="Flow_1"><di:waypoint x="136" y="118"/><di:waypoint x="200" y="118"/></bpmndi:BPMNEdge>
      <bpmndi:BPMNEdge id="Flow_2_di" bpmnElement="Flow_2"><di:waypoint x="300" y="118"/><di:waypoint x="360" y="118"/></bpmndi:BPMNEdge>
    </bpmndi:BPMNPlane>
  </bpmndi:BPMNDiagram>
</bpmn:definitions>`;

const LANED_BPMN = `<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI" xmlns:dc="http://www.omg.org/spec/DD/20100524/DC" xmlns:di="http://www.omg.org/spec/DD/20100524/DI" id="Defs_1" targetNamespace="urn:t">
  <bpmn:collaboration id="Collab_1">
    <bpmn:participant id="Pool_1" name="Company" processRef="Process_1"/>
  </bpmn:collaboration>
  <bpmn:process id="Process_1">
    <bpmn:laneSet id="LaneSet_1">
      <bpmn:lane id="Lane_a" name="Sales"><bpmn:flowNodeRef>Task_1</bpmn:flowNodeRef><bpmn:flowNodeRef>Task_2</bpmn:flowNodeRef></bpmn:lane>
      <bpmn:lane id="Lane_b" name="Finance"><bpmn:flowNodeRef>Task_3</bpmn:flowNodeRef></bpmn:lane>
    </bpmn:laneSet>
    <bpmn:task id="Task_1" name="Quote"/>
    <bpmn:task id="Task_2" name="Approve"/>
    <bpmn:task id="Task_3" name="Invoice"/>
    <bpmn:sequenceFlow id="Flow_1" sourceRef="Task_1" targetRef="Task_2"/>
    <bpmn:sequenceFlow id="Flow_2" sourceRef="Task_2" targetRef="Task_3"/>
  </bpmn:process>
  <bpmndi:BPMNDiagram id="Diagram_1">
    <bpmndi:BPMNPlane id="Plane_1" bpmnElement="Collab_1">
      <bpmndi:BPMNShape id="Pool_1_di" bpmnElement="Pool_1" isHorizontal="true">${bounds(
        100,
        50,
        600,
        400
      )}</bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="Lane_a_di" bpmnElement="Lane_a" isHorizontal="true">${bounds(
        130,
        50,
        570,
        200
      )}</bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="Lane_b_di" bpmnElement="Lane_b" isHorizontal="true">${bounds(
        130,
        250,
        570,
        200
      )}</bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="Task_1_di" bpmnElement="Task_1">${bounds(
        180,
        100,
        100,
        80
      )}</bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="Task_2_di" bpmnElement="Task_2">${bounds(
        460,
        100,
        100,
        80
      )}</bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="Task_3_di" bpmnElement="Task_3">${bounds(
        460,
        310,
        100,
        80
      )}</bpmndi:BPMNShape>
      <bpmndi:BPMNEdge id="Flow_1_di" bpmnElement="Flow_1"><di:waypoint x="280" y="140"/><di:waypoint x="460" y="140"/></bpmndi:BPMNEdge>
      <bpmndi:BPMNEdge id="Flow_2_di" bpmnElement="Flow_2"><di:waypoint x="510" y="180"/><di:waypoint x="510" y="310"/></bpmndi:BPMNEdge>
    </bpmndi:BPMNPlane>
  </bpmndi:BPMNDiagram>
</bpmn:definitions>`;

const OFF_GRID_LANED_BPMN = LANED_BPMN.replace(
  bounds(180, 100, 100, 80),
  bounds(183, 97, 100, 80)
);

const NESTED_BPMN = `<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI" xmlns:dc="http://www.omg.org/spec/DD/20100524/DC" xmlns:di="http://www.omg.org/spec/DD/20100524/DI" id="Defs_1" targetNamespace="urn:t">
  <bpmn:collaboration id="Collab_1">
    <bpmn:participant id="Pool_A" name="Company" processRef="Process_1"/>
  </bpmn:collaboration>
  <bpmn:process id="Process_1">
    <bpmn:laneSet id="LaneSet_1">
      <bpmn:lane id="Lane_a1" name="Top"><bpmn:flowNodeRef>Start_1</bpmn:flowNodeRef></bpmn:lane>
      <bpmn:lane id="Lane_a2" name="Bottom">
        <bpmn:childLaneSet id="LaneSet_2">
          <bpmn:lane id="Lane_b1" name="Sub one"><bpmn:flowNodeRef>Task_1</bpmn:flowNodeRef></bpmn:lane>
          <bpmn:lane id="Lane_b2" name="Sub two"><bpmn:flowNodeRef>End_1</bpmn:flowNodeRef></bpmn:lane>
        </bpmn:childLaneSet>
      </bpmn:lane>
    </bpmn:laneSet>
    <bpmn:startEvent id="Start_1" name="Begin"/>
    <bpmn:task id="Task_1" name="Work"/>
    <bpmn:endEvent id="End_1" name="Done"/>
    <bpmn:sequenceFlow id="Flow_1" sourceRef="Start_1" targetRef="Task_1"/>
    <bpmn:sequenceFlow id="Flow_2" sourceRef="Task_1" targetRef="End_1"/>
  </bpmn:process>
  <bpmndi:BPMNDiagram id="Diagram_1">
    <bpmndi:BPMNPlane id="Plane_1" bpmnElement="Collab_1">
      <bpmndi:BPMNShape id="Pool_A_di" bpmnElement="Pool_A" isHorizontal="true">${bounds(
        100,
        100,
        800,
        400
      )}</bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="Lane_a1_di" bpmnElement="Lane_a1" isHorizontal="true">${bounds(
        130,
        100,
        770,
        150
      )}</bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="Lane_a2_di" bpmnElement="Lane_a2" isHorizontal="true">${bounds(
        130,
        250,
        770,
        250
      )}</bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="Lane_b1_di" bpmnElement="Lane_b1" isHorizontal="true">${bounds(
        160,
        250,
        740,
        125
      )}</bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="Lane_b2_di" bpmnElement="Lane_b2" isHorizontal="true">${bounds(
        160,
        375,
        740,
        125
      )}</bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="Start_1_di" bpmnElement="Start_1">${bounds(
        200,
        157,
        36,
        36
      )}</bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="Task_1_di" bpmnElement="Task_1">${bounds(
        300,
        272,
        100,
        80
      )}</bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="End_1_di" bpmnElement="End_1">${bounds(
        500,
        420,
        36,
        36
      )}</bpmndi:BPMNShape>
      <bpmndi:BPMNEdge id="Flow_1_di" bpmnElement="Flow_1"><di:waypoint x="236" y="175"/><di:waypoint x="350" y="175"/><di:waypoint x="350" y="272"/></bpmndi:BPMNEdge>
      <bpmndi:BPMNEdge id="Flow_2_di" bpmnElement="Flow_2"><di:waypoint x="400" y="312"/><di:waypoint x="518" y="312"/><di:waypoint x="518" y="420"/></bpmndi:BPMNEdge>
    </bpmndi:BPMNPlane>
  </bpmndi:BPMNDiagram>
</bpmn:definitions>`;

const draftSaved = (page: Page, id: string) =>
  page.waitForResponse(
    (response) =>
      response.url().includes(`/api/v1/businessProcesses/${id}/draft`) &&
      response.request().method() === 'PUT'
  );

/**
 * Picks a file on the empty state and confirms the import that opens. The designer behind the dialog
 * saves its blank diagram on its own, so this waits for the save that carries the file's task.
 */
const uploadBpmn = async (
  page: Page,
  id: string,
  file: { name: string; bpmn: string }
) => {
  await page.getByTestId('business-process-upload-input').setInputFiles({
    name: file.name,
    mimeType: 'application/xml',
    buffer: Buffer.from(file.bpmn),
  });
  const imported = page.waitForResponse(
    (response) =>
      response.url().includes(`/api/v1/businessProcesses/${id}/draft`) &&
      response.request().method() === 'PUT' &&
      Boolean(response.request().postData()?.includes('id="Task_1"'))
  );
  await page.getByTestId('business-process-import-submit').click();

  expect((await imported).status()).toBe(200);
};

test.describe(
  'Business process pages',
  { tag: ['@Features', DOMAIN_TAGS.GOVERNANCE] },
  () => {
    test.beforeAll(
      'Create the business process and a table',
      async ({ browser }) => {
        const { apiContext, afterAction } = await performAdminLogin(browser);

        await Promise.all([
          businessProcess.create(apiContext),
          drawn.create(apiContext),
          designed.create(apiContext),
          vendored.create(apiContext),
          publishable.create(apiContext),
          autosaved.create(apiContext),
          described.create(apiContext),
          leaving.create(apiContext),
          pruned.create(apiContext),
          laned.create(apiContext),
          paneled.create(apiContext),
          focused.create(apiContext),
          gripped.create(apiContext),
          jittered.create(apiContext),
          nested.create(apiContext),
          resized.create(apiContext),
          steady.create(apiContext),
          dragged.create(apiContext),
          table.create(apiContext),
        ]);
        const seeded = await Promise.all(
          [
            publishable,
            described,
            leaving,
            pruned,
            laned,
            paneled,
            focused,
            gripped,
            jittered,
            nested,
            resized,
            steady,
            dragged,
          ].map((process) =>
            apiContext.put(
              `/api/v1/businessProcesses/${process.entityResponseData.id}/draft`,
              {
                headers: { 'Content-Type': 'application/xml' },
                data: [laned, gripped].includes(process)
                  ? LANED_BPMN
                  : [nested, resized].includes(process)
                  ? NESTED_BPMN
                  : process === jittered
                  ? OFF_GRID_LANED_BPMN
                  : PUBLISHABLE_BPMN,
              }
            )
          )
        );
        expect(seeded.every((response) => response.ok())).toBeTruthy();
        await afterAction();
      }
    );

    test.afterAll(
      'Delete the business process and the table',
      async ({ browser }) => {
        const { apiContext, afterAction } = await performAdminLogin(browser);

        await Promise.all([
          businessProcess.delete(apiContext),
          drawn.delete(apiContext),
          designed.delete(apiContext),
          vendored.delete(apiContext),
          publishable.delete(apiContext),
          autosaved.delete(apiContext),
          described.delete(apiContext),
          leaving.delete(apiContext),
          pruned.delete(apiContext),
          laned.delete(apiContext),
          paneled.delete(apiContext),
          focused.delete(apiContext),
          gripped.delete(apiContext),
          jittered.delete(apiContext),
          nested.delete(apiContext),
          resized.delete(apiContext),
          steady.delete(apiContext),
          dragged.delete(apiContext),
          table.delete(apiContext),
        ]);
        await afterAction();
      }
    );

    test.beforeEach(async ({ page }) => {
      await redirectToHomePage(page);
    });

    test('upload a BPMN file, link its task to a table and see the link badge on the task', async ({
      page,
    }) => {
      const tableFqn = table.entityResponseData.fullyQualifiedName ?? '';

      await businessProcess.visitDesigner(page);
      await expect(page.getByTestId('business-process-empty')).toBeVisible();

      await uploadBpmn(page, businessProcess.entityResponseData.id, {
        name: 'orders.bpmn',
        bpmn: ORDER_PROCESS_BPMN,
      });

      await expect(page.getByTestId('process-canvas')).toBeVisible();
      await page.getByTestId('bpmn-node-Task_1').click();
      await expect(page.getByTestId('process-element-name-input')).toHaveValue(
        'Store order'
      );

      await page.getByRole('button', { name: 'Link a data asset…' }).click();
      const picker = page.getByTestId('picker-popover');
      const searchResponse = page.waitForResponse('/api/v1/search/query?*');
      await picker.getByRole('textbox').fill(table.entityResponseData.name);
      await searchResponse;

      const linked = page.waitForResponse(
        (response) =>
          response
            .url()
            .includes(
              `/api/v1/businessProcesses/${businessProcess.entityResponseData.id}/links`
            ) && response.request().method() === 'PATCH'
      );
      await picker.getByTestId(`option-${tableFqn}`).click();
      expect((await linked).status()).toBe(200);

      await expect(
        page.getByTestId(`process-link-${table.entityResponseData.id}`)
      ).toBeVisible();

      await expect(
        page.getByTestId('bpmn-node-Task_1').getByTestId('bpmn-link-badge')
      ).toBeVisible();
    });

    test('draw a process on an empty business process, connect, rename, save and see it after a reload', async ({
      page,
    }) => {
      const task = page.locator('[data-testid^="bpmn-node-Task_"]');
      const start = page.locator('[data-testid^="bpmn-node-StartEvent_"]');

      await drawn.visitDesigner(page);
      await page.getByRole('button', { name: 'Draw' }).click();
      await page.getByTestId('palette-startEvent').click();
      const canvas = page.getByTestId('process-canvas');
      const canvasBox = await canvas.boundingBox();
      if (!canvasBox) {
        throw new Error('The canvas has no box');
      }
      await page.getByTestId('palette-task').dragTo(canvas, {
        targetPosition: { x: canvasBox.width * 0.8, y: canvasBox.height * 0.3 },
      });

      await start.click();
      const handle = page.getByTestId('process-connect-handle');
      const handleBox = await handle.boundingBox();
      const taskBox = await task.boundingBox();
      if (!handleBox || !taskBox) {
        throw new Error('The connect handle or the task has no box');
      }
      await page.mouse.move(
        handleBox.x + handleBox.width / 2,
        handleBox.y + handleBox.height / 2
      );
      await page.mouse.down();
      await page.mouse.move(
        taskBox.x + taskBox.width / 2,
        taskBox.y + taskBox.height / 2,
        { steps: 10 }
      );
      await page.mouse.up();
      await expect(
        page.locator('[data-testid^="bpmn-edge-SequenceFlow_"]')
      ).toHaveCount(1);

      await task.dblclick();
      await page.getByTestId('process-rename-input').fill('Review order');
      await page.keyboard.press('Enter');
      await expect(page.getByTestId('process-canvas')).toContainText(
        'Review order'
      );

      const saved = draftSaved(page, drawn.entityResponseData.id);
      await page.getByTestId('business-process-save').click();
      expect((await saved).status()).toBe(200);

      await page.reload();

      await expect(page.getByTestId('process-canvas')).toContainText(
        'Review order'
      );
      await expect(task).toHaveCount(1);
    });

    test('design with the palette and the context pad, rename with Enter, undo, redo and nudge', async ({
      page,
    }) => {
      const userTask = page.locator('[data-testid^="bpmn-node-UserTask_"]');
      const endEvent = page.locator('[data-testid^="bpmn-node-EndEvent_"]');

      await designed.visitDesigner(page);
      await page.getByRole('button', { name: 'Draw' }).click();
      await expect(page.getByTestId('process-designer-status')).toContainText(
        'BPMN 2.0'
      );

      await page
        .getByTestId('palette-userTask')
        .dragTo(page.getByTestId('process-canvas'));
      await expect(userTask).toHaveCount(1);

      await page.getByTestId('pad-append-endEvent').click();
      await expect(endEvent).toHaveCount(1);
      await expect(
        page.locator('[data-testid^="bpmn-edge-SequenceFlow_"]')
      ).toHaveCount(1);

      await userTask.click();
      await page.keyboard.press('Enter');
      await page.getByTestId('process-rename-input').fill('Validate order');
      await page.keyboard.press('Enter');
      await expect(page.getByTestId('process-canvas')).toContainText(
        'Validate order'
      );

      await expect(
        page.locator('.react-flow__node').filter({ has: userTask })
      ).toBeFocused();
      const before = await userTask.boundingBox();
      if (!before) {
        throw new Error('The user task has no box on the canvas');
      }
      await page.keyboard.press('ArrowRight');
      await expect
        .poll(async () => (await userTask.boundingBox())?.x ?? before.x)
        .toBeGreaterThan(before.x);

      await page.keyboard.press('ControlOrMeta+z');
      await page.keyboard.press('ControlOrMeta+z');
      await expect(page.getByTestId('process-canvas')).not.toContainText(
        'Validate order'
      );

      await page.keyboard.press('ControlOrMeta+Shift+z');
      await expect(page.getByTestId('process-canvas')).toContainText(
        'Validate order'
      );
    });

    test('select a sequence flow inside a lane with and without the lane selected', async ({
      page,
    }) => {
      await laned.visitDesigner(page);
      const hit = page.locator(
        '[data-testid="rf__edge-Flow_1"] polyline[pointer-events="stroke"]'
      );
      await expect(hit).toBeAttached();

      const clickMiddle = async () => {
        const box = await hit.boundingBox();
        if (!box) {
          throw new Error('Flow_1 has no box on the canvas');
        }
        await page.mouse.click(box.x + box.width / 2, box.y + box.height / 2);
      };

      await clickMiddle();
      await expect(page.getByTestId('process-flow-ends')).toBeVisible();

      await page
        .getByTestId('bpmn-node-Lane_a')
        .click({ position: { x: 150, y: 20 } });
      await expect(page.getByTestId('process-flow-ends')).toBeHidden();
      await clickMiddle();
      await expect(page.getByTestId('process-flow-ends')).toBeVisible();
    });

    test('rename a task by typing over the selected name', async ({ page }) => {
      await laned.visitDesigner(page);
      const task = page.getByTestId('bpmn-node-Task_1');

      await task.click();
      await page.keyboard.press('Enter');
      await expect(page.getByTestId('process-rename-input')).toBeFocused();
      await page.keyboard.type('Draft quote');
      await page.keyboard.press('Enter');

      await expect(task).toContainText('Draft quote');
      await expect(task).not.toContainText('Quote');
    });

    test('move one shape of an uploaded file, save, and keep its extension elements in the XML after a reload', async ({
      page,
    }) => {
      await vendored.visitDesigner(page);
      await uploadBpmn(page, vendored.entityResponseData.id, {
        name: 'vendor.bpmn',
        bpmn: VENDOR_PROCESS_BPMN,
      });
      await expect(page.getByTestId('bpmn-node-Task_1')).toBeVisible();

      const box = await page.getByTestId('bpmn-node-Task_1').boundingBox();
      if (!box) {
        throw new Error('The task has no box on the canvas');
      }
      await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);
      await page.mouse.down();
      await page.mouse.move(
        box.x + box.width / 2,
        box.y + box.height / 2 + 120,
        {
          steps: 10,
        }
      );
      await page.mouse.up();

      const saved = draftSaved(page, vendored.entityResponseData.id);
      await page.getByTestId('business-process-save').click();
      expect((await saved).status()).toBe(200);

      await page.reload();
      await page.getByTestId('process-tab-xml').click();
      const xml = await page.getByTestId('process-xml-editor').inputValue();

      expect(xml).toContain(VENDOR_META);
      expect(xml).toContain('<vendor:unknown id="U1">keep me</vendor:unknown>');
      expect(xml).not.toContain(
        '<dc:Bounds x="200" y="78" width="100" height="80"/>'
      );
    });

    test('edit a performer, wait for the autosave and see it after a reload', async ({
      page,
    }) => {
      await autosaved.visitDesigner(page);
      await uploadBpmn(page, autosaved.entityResponseData.id, {
        name: 'invoice.bpmn',
        bpmn: PUBLISHABLE_BPMN,
      });
      await page.getByTestId('bpmn-node-Task_1').click();

      const saved = draftSaved(page, autosaved.entityResponseData.id);
      await page.getByTestId('process-element-performer').fill('Finance');
      expect((await saved).status()).toBe(200);

      await page.reload();
      await page.getByTestId('bpmn-node-Task_1').click();

      await expect(page.getByTestId('process-element-performer')).toHaveValue(
        'Finance'
      );
    });

    test('delete the focused task with the keyboard and keep focus on the next element', async ({
      page,
    }) => {
      await pruned.visitDesigner(page);
      const task = page.getByTestId('bpmn-node-Task_1');
      await page.locator('.react-flow__node').filter({ has: task }).focus();
      await task.click();

      await page.keyboard.press('Delete');

      await expect(task).toHaveCount(0);
      await expect(
        page.locator('.react-flow__node:focus').getByTestId('bpmn-node-End_1')
      ).toHaveCount(1);
    });

    test('Delete and the arrow keys act at once after a palette add, a pad append and the pad Delete', async ({
      page,
    }) => {
      const nodeOf = (prefix: string) =>
        page.locator('.react-flow__node').filter({
          has: page.locator(`[data-testid^="bpmn-node-${prefix}"]`),
        });
      await focused.visitDesigner(page);

      await page
        .getByTestId('palette-userTask')
        .dragTo(page.getByTestId('process-canvas'), {
          targetPosition: { x: 400, y: 300 },
        });
      await expect(nodeOf('UserTask_')).toBeFocused();
      await page.keyboard.press('Delete');
      await expect(nodeOf('UserTask_')).toHaveCount(0);

      await page.getByTestId('bpmn-node-Task_1').click();
      await page.getByTestId('pad-append-userTask').click();
      await expect(nodeOf('UserTask_')).toBeFocused();
      await page.keyboard.press('Delete');
      await expect(nodeOf('UserTask_')).toHaveCount(0);

      await page.getByTestId('bpmn-node-Task_1').click();
      await page.getByTestId('pad-delete').click();
      await expect(page.getByTestId('bpmn-node-Task_1')).toHaveCount(0);
      await expect(
        page.locator(
          '.react-flow__node:focus, .react-flow__edge:focus, .react-flow__panel button:focus'
        )
      ).toHaveCount(1);
    });

    test('grab the resize handle of a selected lane that lies above another lane and resize it', async ({
      page,
    }) => {
      await gripped.visitDesigner(page);
      await page
        .getByTestId('bpmn-node-Lane_a')
        .click({ position: { x: 150, y: 20 } });
      const handle = page.locator('.react-flow__resize-control');
      const box = await handle.boundingBox();
      if (!box) {
        throw new Error('The selected lane has no resize handle');
      }
      const centre = { x: box.x + box.width / 2, y: box.y + box.height / 2 };

      expect(
        await page.evaluate(
          ({ x, y }) =>
            Boolean(
              document
                .elementFromPoint(x, y)
                ?.closest('.react-flow__resize-control')
            ),
          centre
        )
      ).toBe(true);

      const lane = page.getByTestId('bpmn-node-Lane_a');
      const before = await lane.boundingBox();
      await page.mouse.move(centre.x, centre.y);
      await page.mouse.down();
      await page.mouse.move(centre.x, centre.y + 30, { steps: 6 });
      await page.mouse.up();

      await expect
        .poll(async () => (await lane.boundingBox())?.height ?? 0)
        .toBeGreaterThan(before?.height ?? Infinity);
    });

    test('grab and resize the selected pool, the lane with child lanes and the last child lane', async ({
      page,
    }) => {
      const handle = page.locator('.react-flow__resize-control');
      const selectedId = () =>
        page.evaluate(
          () =>
            document
              .querySelector('.react-flow__node.selected')
              ?.getAttribute('data-id') ?? ''
        );

      for (const id of ['Pool_A', 'Lane_a2', 'Lane_b2']) {
        await nested.visitDesigner(page);
        await page
          .getByTestId(`bpmn-node-${id}`)
          .click({ position: { x: 10, y: 60 } });
        await expect.poll(selectedId).toBe(id);
        await expect(handle).toHaveCount(1);

        const box = await handle.boundingBox();
        if (!box) {
          throw new Error(`${id} has no resize handle`);
        }
        const centre = { x: box.x + box.width / 2, y: box.y + box.height / 2 };
        expect(
          await page.evaluate(
            ({ x, y }) =>
              Boolean(
                document
                  .elementFromPoint(x, y)
                  ?.closest('.react-flow__resize-control')
              ),
            centre
          ),
          `the handle of ${id} is covered`
        ).toBe(true);

        const shape = page.getByTestId(`bpmn-node-${id}`);
        const before = await shape.boundingBox();
        await page.mouse.move(centre.x, centre.y);
        await page.mouse.down();
        await page.mouse.move(centre.x + 10, centre.y + 30, { steps: 6 });
        await page.mouse.up();

        await expect
          .poll(async () => (await shape.boundingBox())?.height ?? 0)
          .toBeGreaterThan(before?.height ?? Infinity);
        await expect(page.getByTestId('canvas-undo')).toBeEnabled();
        const after = await shape.boundingBox();

        expect(after?.x, `${id} keeps its left edge`).toBeCloseTo(
          before?.x ?? NaN,
          0
        );
        expect(after?.y, `${id} keeps its top edge`).toBeCloseTo(
          before?.y ?? NaN,
          0
        );
      }
    });

    test('resizing a shape inside a nested lane keeps it in place', async ({
      page,
    }) => {
      await resized.visitDesigner(page);
      const shape = page.getByTestId('bpmn-node-Task_1');
      await shape.click();
      const corner = page.locator(
        '.react-flow__resize-control.handle.bottom.right'
      );
      const before = await shape.boundingBox();
      const box = await corner.boundingBox();
      if (!before || !box) {
        throw new Error('Task_1 has no bottom-right resize handle');
      }
      const centre = { x: box.x + box.width / 2, y: box.y + box.height / 2 };
      const saved = draftSaved(page, resized.entityResponseData.id);
      await page.mouse.move(centre.x, centre.y);
      await page.mouse.down();
      await page.mouse.move(centre.x + 30, centre.y + 20, { steps: 6 });
      await page.mouse.up();

      const stored =
        (await saved)
          .request()
          .postData()
          ?.match(/bpmnElement="Task_1"[^>]*>\s*<dc:Bounds([^/]*)\/>/)?.[1] ??
        '';
      expect(stored).toContain('x="300"');
      expect(stored).toContain('y="272"');
      expect(stored).not.toContain('width="100"');
      const after = await shape.boundingBox();

      expect(after?.width).toBeGreaterThan(before.width);
      expect(after?.x, 'Task_1 keeps its left edge').toBeCloseTo(before.x, 0);
      expect(after?.y, 'Task_1 keeps its top edge').toBeCloseTo(before.y, 0);
    });

    test('an edit never hides the shapes on the canvas, so the moved shape keeps focus', async ({
      page,
    }) => {
      await steady.visitDesigner(page);
      const task = page.getByTestId('bpmn-node-Task_1');
      await task.click();
      await page.evaluate(() => {
        const hidden: string[] = [];
        (window as unknown as { hiddenShapes: string[] }).hiddenShapes = hidden;
        new MutationObserver((records) =>
          records.forEach(({ target, oldValue }) => {
            const node = target as HTMLElement;
            if (
              node.classList.contains('react-flow__node') &&
              (node.style.visibility === 'hidden' ||
                Boolean(oldValue?.includes('visibility: hidden')))
            ) {
              hidden.push(node.dataset.id ?? '');
            }
          })
        ).observe(document.querySelector('.react-flow') as Node, {
          attributeFilter: ['style'],
          attributeOldValue: true,
          subtree: true,
        });
      });
      const before = await task.boundingBox();
      await page.keyboard.press('ArrowRight');
      await expect
        .poll(async () => (await task.boundingBox())?.x ?? 0)
        .toBeGreaterThan(before?.x ?? Infinity);

      expect(
        await page.evaluate(
          () => (window as unknown as { hiddenShapes: string[] }).hiddenShapes
        )
      ).toEqual([]);
      await expect(
        page.locator('.react-flow__node').filter({ has: task })
      ).toBeFocused();
    });

    test('a child lane stays selectable while its parent lane is selected', async ({
      page,
    }) => {
      await nested.visitDesigner(page);
      await page
        .getByTestId('bpmn-node-Lane_a2')
        .click({ position: { x: 10, y: 60 } });
      await page
        .getByTestId('bpmn-node-Lane_b1')
        .click({ position: { x: 10, y: 60 } });

      await expect(page.locator('.react-flow__node.selected')).toHaveAttribute(
        'data-id',
        'Lane_b1'
      );
    });

    test('open a process with the whole diagram in view', async ({ page }) => {
      await laned.visitDesigner(page);
      const canvas = page.getByTestId('process-canvas');
      const pool = page.getByTestId('bpmn-node-Pool_1');
      const overhang = async () => {
        const [outer, inner] = await Promise.all([
          canvas.boundingBox(),
          pool.boundingBox(),
        ]);

        return outer && inner
          ? Math.max(
              outer.x - inner.x,
              inner.x + inner.width - outer.x - outer.width,
              outer.y - inner.y,
              inner.y + inner.height - outer.y - outer.height
            )
          : Number.POSITIVE_INFINITY;
      };

      await expect.poll(overhang).toBeLessThanOrEqual(0);
    });

    test('the resize handle of a container is at least 24 by 24 pixels at every zoom', async ({
      page,
    }) => {
      await gripped.visitDesigner(page);
      await page
        .getByTestId('bpmn-node-Lane_a')
        .click({ position: { x: 150, y: 20 } });
      const handle = page.locator('.react-flow__resize-control');

      for (const zoom of ['canvas-zoom-out', 'canvas-zoom-in', 'canvas-fit']) {
        await page.getByTestId(zoom).click();
        await page.getByTestId(zoom).click();
        await expect
          .poll(async () => {
            const box = await handle.boundingBox();

            return Math.min(box?.width ?? 0, box?.height ?? 0);
          }, zoom)
          .toBeGreaterThanOrEqual(24);
      }
    });

    test('dragging an unselected shape selects it, so the arrow keys and Delete act on it', async ({
      page,
    }) => {
      await dragged.visitDesigner(page);
      const task = page.getByTestId('bpmn-node-Task_1');
      const box = await task.boundingBox();
      if (!box) {
        throw new Error('Task_1 has no box on the canvas');
      }
      const centre = { x: box.x + box.width / 2, y: box.y + box.height / 2 };

      await page.mouse.move(centre.x, centre.y);
      await page.mouse.down();
      await page.mouse.move(centre.x + 40, centre.y + 40, { steps: 6 });
      await page.mouse.up();

      await expect(page.locator('.react-flow__node.selected')).toHaveAttribute(
        'data-id',
        'Task_1'
      );
      const moved = await task.boundingBox();
      await page.keyboard.press('ArrowRight');
      await expect
        .poll(async () => (await task.boundingBox())?.x ?? 0)
        .toBeGreaterThan(moved?.x ?? Infinity);

      await page.keyboard.press('Delete');
      await expect(task).toHaveCount(0);
    });

    test('a click with a pixel of pointer jitter only selects an off-grid shape', async ({
      page,
    }) => {
      await jittered.visitDesigner(page);
      const task = page.getByTestId('bpmn-node-Task_1');
      const box = await task.boundingBox();
      if (!box) {
        throw new Error('Task_1 has no box on the canvas');
      }
      const centre = { x: box.x + box.width / 2, y: box.y + box.height / 2 };

      await page.mouse.move(centre.x, centre.y);
      await page.mouse.down();
      await page.mouse.move(centre.x + 1, centre.y + 1);
      await page.mouse.up();

      await expect(page.getByTestId('process-context-pad')).toBeVisible();
      await expect(page.getByTestId('canvas-undo')).toBeDisabled();

      await page.mouse.move(centre.x, centre.y);
      await page.mouse.down();
      await page.mouse.move(centre.x + 40, centre.y + 40, { steps: 6 });
      await page.mouse.up();

      await expect(page.getByTestId('canvas-undo')).toBeEnabled();
    });

    test('go back to the list within the autosave delay and find the edit when the process is reopened', async ({
      page,
    }) => {
      await leaving.visitDesigner(page);
      await page.getByTestId('bpmn-node-Task_1').click();

      await page
        .getByTestId('process-element-name-input')
        .fill('Settle invoice');
      await page
        .getByTestId('process-designer-title')
        .waitFor({ state: 'visible' });
      const left = draftSaved(page, leaving.entityResponseData.id);
      await page
        .getByRole('navigation', { name: 'Breadcrumb' })
        .getByRole('link', { name: 'Business Processes' })
        .click();
      expect((await left).status()).toBe(200);

      await page
        .getByTestId(`business-process-row-${leaving.entityResponseData.name}`)
        .click();

      await expect(page.getByTestId('process-canvas')).toContainText(
        'Settle invoice'
      );
    });

    test('edit the description in the process panel and see it after a reload', async ({
      page,
    }) => {
      await described.visitDesigner(page);
      const description = page
        .getByTestId('process-description')
        .getByRole('textbox');
      await description.fill('Settles approved invoices');

      const patched = page.waitForResponse(
        (response) =>
          response
            .url()
            .endsWith(
              `/api/v1/businessProcesses/${described.entityResponseData.id}`
            ) && response.request().method() === 'PATCH'
      );
      await description.blur();
      expect((await patched).status()).toBe(200);

      await page.reload();

      await expect(
        page.getByTestId('process-description').getByRole('textbox')
      ).toHaveValue('Settles approved invoices');
    });

    test('show the BPMN XML only under its tab and keep an unapplied edit when switching tabs', async ({
      page,
    }) => {
      await paneled.visitDesigner(page);
      const xmlPanel = page.getByTestId('process-xml-panel');

      await expect(page.getByTestId('process-description')).toBeVisible();
      await expect(xmlPanel).toBeHidden();

      await page.getByTestId('process-tab-xml').click();
      await expect(xmlPanel).toBeVisible();
      await expect(page.getByTestId('process-description')).toBeHidden();

      const editor = page.getByTestId('process-xml-editor');
      await editor.fill(`${await editor.inputValue()}<!-- unapplied -->`);
      await expect(page.getByTestId('process-xml-apply')).toBeVisible();

      await page.getByTestId('process-tab-properties').click();
      await expect(xmlPanel).toBeHidden();
      await expect(page.getByTestId('process-description')).toBeVisible();

      await page.getByTestId('process-tab-xml').click();
      await expect(editor).toHaveValue(/<!-- unapplied -->$/);
      await expect(page.getByTestId('process-xml-apply')).toBeVisible();
    });

    test('read the BPMN XML in a monospace font without wrapping, scrolling sideways', async ({
      page,
    }) => {
      await paneled.visitDesigner(page);
      await page.getByTestId('process-tab-xml').click();
      const editor = page.getByTestId('process-xml-editor');
      const style = await editor.evaluate((element) => {
        const { fontFamily, whiteSpace } = getComputedStyle(element);

        return {
          fontFamily,
          whiteSpace,
          scrollsSideways: element.scrollWidth > element.clientWidth,
        };
      });

      expect(style.fontFamily).toMatch(/mono/i);
      expect(style.whiteSpace).toBe('pre');
      expect(style.scrollsSideways).toBe(true);
    });

    test('publish, then a viewer without EditAll gets the read-only process page with the published diagram, not a later draft edit', async ({
      dataConsumerPage,
      page,
    }) => {
      await publishable.visitDesigner(page);
      await page.getByTestId('bpmn-node-Task_1').click();

      await expect(page.getByTestId('process-palette')).toBeVisible();
      await expect(page.getByTestId('process-context-pad')).toBeVisible();

      const published = page.waitForResponse(
        (response) =>
          response
            .url()
            .includes(
              `/api/v1/businessProcesses/${publishable.entityResponseData.id}/publish`
            ) && response.request().method() === 'PUT'
      );
      await page.getByTestId('business-process-publish').click();
      expect((await published).status()).toBe(200);
      await expect(page.getByTestId('process-status-badge')).toContainText(
        'Published'
      );

      const edited = draftSaved(page, publishable.entityResponseData.id);
      await page.getByTestId('process-element-name-input').fill('Draft only');
      expect((await edited).status()).toBe(200);
      await expect(page.getByTestId('process-status-badge')).toContainText(
        'Unpublished changes'
      );

      await page.getByTestId('process-status-badge').click();

      await expect(page.getByTestId('version-button')).toHaveText('v1 · 0.2');
      await expect(page.getByRole('button', { name: 'v1 0.2' })).toBeVisible();
      await expect(
        page.getByRole('button', { name: 'v0.1', exact: true })
      ).toBeVisible();

      await publishable.visitDesigner(dataConsumerPage);

      await expect(dataConsumerPage).not.toHaveURL(/\/edit$/);
      await expect(dataConsumerPage.getByTestId('process-view')).toBeVisible();
      await expect(
        dataConsumerPage.getByTestId('process-canvas')
      ).toContainText('Approve invoice');
      await expect(
        dataConsumerPage.getByTestId('process-canvas')
      ).not.toContainText('Draft only');
      await expect(
        dataConsumerPage.getByTestId('business-process-save')
      ).toHaveCount(0);
      await expect(dataConsumerPage.getByTestId('process-palette')).toHaveCount(
        0
      );
      await expect(
        dataConsumerPage.getByTestId('process-view-edit')
      ).toHaveCount(0);
      await expect(
        dataConsumerPage.getByTestId('process-designer-title')
      ).toContainText(publishable.entity.displayName);
      await expect(
        dataConsumerPage.getByTestId('process-view-export')
      ).toBeEnabled();
      await expect(
        dataConsumerPage.getByTestId('process-version-v1')
      ).toContainText('Published');

      await dataConsumerPage.getByTestId('bpmn-node-Task_1').click();

      await expect(
        dataConsumerPage.getByTestId('process-view-step')
      ).toContainText('Approve invoice');
      await expect(
        dataConsumerPage.getByTestId('process-view-panel').getByRole('textbox')
      ).toHaveCount(0);
      await expect(
        dataConsumerPage.getByTestId('process-context-pad')
      ).toHaveCount(0);
      await expect(
        dataConsumerPage.locator('.react-flow__resize-control')
      ).toHaveCount(0);
    });
  }
);
